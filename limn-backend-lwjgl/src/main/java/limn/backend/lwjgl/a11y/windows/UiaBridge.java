package limn.backend.lwjgl.a11y.windows;

import limn.accessibility.Accessible;
import limn.accessibility.AccessibleEvent;
import limn.accessibility.AccessibleNode;
import limn.accessibility.AccessibleTree;
import limn.accessibility.StateNames;
import limn.backend.AccessibilityBridge;
import limn.backend.lwjgl.a11y.PlatformBridge;
import limn.concurrent.internal.Threads;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The UI Automation bridge: what an application hands its window so that a screen reader on
 * Windows can read it.
 *
 * <p>An application installs it by handing it to the window and nothing else happens until a client
 * asks. {@link #openIfEnabled} answers {@link AccessibilityBridge#NONE} on a machine with no UI
 * Automation, which is every machine that is not Windows, so a cross-platform application can call
 * it unconditionally.
 *
 * <p><b>What lives here and which thread owns it</b>. The tree() tree is a {@code volatile} field
 * written by the user-interface thread and read by any RPC thread; the registry is concurrent
 * because an element is minted the first time a client navigates to a node and up to three RPC
 * threads may reach the same unvisited node at once; the listening gate is no state at all, because
 * UI Automation answers it. Nothing here holds a widget, and no widget can reach anything here — a
 * client may hold an element for minutes, and one that reached a widget would pin a detached
 * subtree for exactly that long.
 *
 * <p><b>What is not yet verified.</b> Everything above the platform calls is exercised by this
 * module's own tests on any machine. The calls into {@code uiautomationcore} and the window
 * procedure this attaches to one are not, and cannot be from here: they need a window, a client and
 * a screen reader. Phase 6 is finished when a client attaching to an idle window gets a tree and
 * NVDA reads the demo, and that run is the remaining work.
 */
public final class UiaBridge extends PlatformBridge {

    /** Written by the user-interface thread on publish, read by every RPC thread. */

    /** The host, for the verbs a client performs. Written on attach, read on RPC threads. */

    /** Node identifier to element, and interface pointer back to it. */
    private final UiaElements elements = new UiaElements();

    /**
     * Interface pointer to the object behind it, for the pointers an element's object built when it
     * was minted: its identity pointer, which every reader here goes by (a hand-over, the
     * disconnect's liveness check, the whole-registry empty, which frees by object identity), and
     * the fixed and pattern interfaces built with it. A pattern interface built later, when the
     * snapshot first serves it, is not entered: nothing looks an object up by that pointer.
     */
    private final Map<Long, UiaObject> objects = new ConcurrentHashMap<>();

    /** The window this tree is drawn in. */
    private final long hwnd;

    /** The last root provider handed to UI Automation, so detaching can disconnect it. */
    private volatile long rootProviderForDisconnect;

    /** The procedure this bridge put in front of the window's own, or {@code null}. */
    private volatile UiaWindow attachedWindow;

    /** What the user-interface thread has handed over and the drain thread has not yet raised. */
    private final UiaEvents events = new UiaEvents();

    /**
     * The thread that raises, or {@code null} while nothing has been emitted since the last stop.
     * Written by the user-interface thread only: started lazily by {@link #emit}, stopped and
     * joined by the whole-registry empty, which is the one order the threading rules allow.
     */
    private Thread drain;

    /** Set once the platform half is gone, so a late emit starts no thread nobody will stop. */
    private volatile boolean closed;

    /**
     * True while the whole-registry empty holds {@link #vendGuard} on the user-interface thread.
     * Its withdraw and its disconnects pump the thread's sent messages, so a {@code WM_GETOBJECT}
     * that arrives meanwhile is answered from inside them, and a hand-over that UI Automation
     * makes from an answer thread while the user-interface thread waits on it can reach this
     * bridge: both read this ({@link #answerGetObject}, {@link #handOverFromAnotherWindow}).
     */
    private volatile boolean emptying;

    /**
     * Every bridge holding a published tree in this process, so that a cursor resolved into a
     * native popup's tree ({@link AccessibleTree#activeDescendant()} may name a node
     * another window minted) is answered and raised through the provider of the window that holds
     * it. Added on a publish, removed on detach; read by drain and RPC threads.
     */
    private static final java.util.Set<UiaBridge> OPEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Held by the whole-registry empty while it frees this bridge's elements, and by every entry
     * that reaches one of them <b>from another window</b>: that window's drain thread raising a
     * focus change or a {@code HasKeyboardFocus} change here ({@link #raiseOnElement}), and that
     * window's RPC thread
     * handing this window's element to UI Automation from its own {@code GetFocus}
     * ({@link #handOverFromAnotherWindow}). So the empty never frees an element such a raise or
     * hand-over is standing on, and neither mints into a registry the empty is clearing. This
     * bridge's own drain needs no such guard, because the empty stops and joins it first. Its own
     * RPC calls do not take it either: they arrive through its own provider, whose root the empty
     * disconnects first, and a call arriving through another window's provider, still connected,
     * has not even that. The one hand-over that does not wait for it is an answer thread's while
     * the empty holds it ({@link #emptying}).
     */
    private final Object vendGuard = new Object();

    /**
     * One focus change raised: the bridge whose element it was raised on (another window's, for a
     * cursor in a native popup) and the node.
     *
     * @param owner  the bridge holding the element; compared by identity
     * @param nodeId the node
     */
    private record Announced(UiaBridge owner, long nodeId) {
    }

    /**
     * The last effective focus announced in this process, by whichever bridge's drain raised it
     * (each bridge remembers the last effective focus it announced; one memory for the process,
     * because UI Automation has one focus and a raise in another window moves it). A focus event
     * that names it again is not raised again; a re-announcement after a collapse or the model's
     * INVALIDATED is, whatever it names. Forgotten when nothing in a window is focused, when a
     * window is deactivated, and when the bridge that owns it empties.
     */
    private static final java.util.concurrent.atomic.AtomicReference<Announced> ANNOUNCED =
            new java.util.concurrent.atomic.AtomicReference<>();

    /**
     * How many event subscriptions covering this window are standing: added minus removed. The
     * spike's reading of whether a gate can be per window; not yet a gate.
     */
    private final java.util.concurrent.atomic.AtomicInteger advised =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * How long after a client's {@code WM_GETOBJECT} this window counts as read by someone who
     * never subscribed. Two seconds: an inspector or a test harness re-enters through the window
     * when it re-finds it, and a walk paid for two seconds after each of those is the price of
     * showing such a client a current tree rather than the one from its last ask.
     */
    static final long ASKED_WINDOW_NANOS = 2_000_000_000L;

    /** When a client last asked this window for its root, on {@link #clock}'s scale; never, at first. */
    private volatile long lastAskedNanos = Long.MIN_VALUE / 2;

    /**
     * Whether a client has asked and has not yet been told of a change. Set by every ask, cleared
     * by the first raise that reaches an element a client holds — so a reader that looked at this
     * window and then waited hears the next thing that happens in it, however long that takes,
     * and decides on that whether to subscribe. Measured on the guest: NVDA asks for the root
     * three times when a window appears, hears nothing if the gate closes before the focus first
     * moves, and subscribes once it has followed one focus event.
     */
    private volatile boolean owedAnEvent;

    private final java.util.function.LongSupplier clock;

    /**
     * The node the event just drained raised {@code CARET_MOVED} on, or {@code 0}: a
     * {@code TEXT_SELECTION_CHANGED} on the same node right behind it is the same
     * {@code Text_TextSelectionChanged} and is not raised twice. Drain thread only.
     */
    private long caretJustRaised;

    /**
     * Why a re-announcement of the effective focus is owed — the cause the trace names — or
     * {@code null} when none is. Set by a sweep (this queue's collapse marker, or the model's
     * {@code INVALIDATED}) and cleared by {@link #reannounce}, which raises it at the tail's place:
     * before the first event after the tail's {@code STRUCTURE_CHANGED}s, or at the frame's end.
     * Drain thread only.
     */
    private String reannounceOwed;

    /**
     * Whether this frame handed over something that can leave a re-announcement owed — a collapse
     * of this queue, or the model's own {@code INVALIDATED} — so that {@link #frameEnded} marks the
     * boundary only in the frames where the drain thread can be waiting for one. A window whose
     * frames are ordinary never wakes the drain thread for a marker it would discard.
     * User-interface thread only: written by {@link #emit}, read and cleared by {@link #frameEnded}.
     */
    private boolean frameEndOwed;

    private UiaBridge(long hwnd, java.util.function.LongSupplier clock) {
        this.hwnd = hwnd;
        this.clock = clock;
    }

    /**
     * Opens a bridge if this machine has UI Automation, and otherwise nothing.
     *
     * <p>The gate is read before anything is allocated: a window on a machine with no screen reader
     * is meant to cost one call and never a registry, an element or a thread.
     *
     * @param hwnd the window handle to place the tree under, from the backend's native window
     * @return a bridge, or {@link AccessibilityBridge#NONE} on a machine with no UI Automation
     */
    /**
     * Takes the bridge's window procedure off {@code hwnd} for a while, if it has one there, so that
     * the OpenGL runtime can take its own off as it is unloaded.
     *
     * @param hwnd a window the backend made
     */
    public static void stepAside(long hwnd) {
        UiaWindow window = UiaWindow.on(hwnd);
        if (window != null) {
            window.stepAside();
        }
    }

    /** Puts the bridge's window procedure back on {@code hwnd} after {@link #stepAside}. */
    public static void stepBack(long hwnd) {
        UiaWindow window = UiaWindow.on(hwnd);
        if (window != null) {
            window.stepBack();
        }
    }

    public static AccessibilityBridge openIfEnabled(long hwnd) {
        if (!Uia.isAvailable() || !UiaWindow.isAvailable() || hwnd == 0) {
            return AccessibilityBridge.NONE;
        }
        UiaBridge bridge = new UiaBridge(hwnd, System::nanoTime);
        bridge.attachedWindow = UiaWindow.attach(hwnd, bridge);
        // A window whose procedure could not be replaced is a window no client can ask, so there
        // is nothing for this bridge to answer and no reason to make the scene walk for it.
        return bridge.attachedWindow == null ? AccessibilityBridge.NONE : bridge;
    }

    /**
     * The same bridge without the platform gate, so that everything above the platform calls can
     * be exercised on a machine that has none.
     *
     * <p>Package-private and used by this module's own tests only. It is not a way to install a
     * bridge on a machine with no UI Automation: the platform calls it makes are all no-ops there,
     * so what it serves is elements nobody can reach.
     *
     * @param hwnd a window handle, which may be anything on a machine with no windows
     * @return a bridge
     */
    static UiaBridge withoutTheGate(long hwnd) {
        return new UiaBridge(hwnd, System::nanoTime);
    }

    /** The same, on a clock a test moves. */
    static UiaBridge withoutTheGate(long hwnd, java.util.function.LongSupplier clock) {
        return new UiaBridge(hwnd, clock);
    }

    /** @return when a client last asked for the root, on the clock's scale; for tests. */
    long lastAskedForTests() {
        return lastAskedNanos;
    }

    /** @param nodeId a node from the tree() tree
     *  @return the object serving it, or {@code null} if the tree does not hold it. For tests. */
    UiaObject objectFor(long nodeId) {
        UiaElement element = elementOf(nodeId);
        return element == null ? null : objects.get(element.pointer());
    }

    /**
     * @return the context the provider slots read, so a test can ask it the same questions UI
     *         Automation does. It exists because the one defect this file has had since it was
     *         written was invisible to every test here: the context's own answers were reached
     *         only from a live client
     */
    UiaProvider.Context contextForTests() {
        return context;
    }

    /** @return how many nodes this bridge currently holds an element for */
    int elementCount() {
        return elements.size();
    }

    /** @return the drain thread while one is running, for tests. */
    int objectCountForTests() {
        return objects.size();
    }

    Thread drainThreadForTests() {
        return drain;
    }

    /** @return how many times the queue has collapsed since this bridge opened. */
    int collapses() {
        return events.collapses();
    }

    /** @return how many events and markers are waiting to be drained, for tests. */
    int eventsWaitingForTests() {
        return events.size();
    }

    /** @return how many client event subscriptions cover this window right now. */
    int advisedEvents() {
        return advised.get();
    }

    /**
     * @param nodeId a node
     * @return whether a client has ever asked for it, so that an event on it reaches the platform
     *         rather than returning at the top of {@link #emit}. A peek and never a mint: this is
     *         what the live probe reads to tell a raise from a skip when it counts, and a probe
     *         that minted elements while counting would be counting its own
     */
    boolean holdsElementFor(long nodeId) {
        return elements.peek(nodeId) != null;
    }

    /**
     * <p>Asked once per frame on the user-interface thread, and answered <b>per window</b>.
     *
     * <p>{@code UiaClientsAreListening()} alone was the gate until 2026-09-07, and it is
     * process-wide: true once any client in the session holds any event handler, which on the
     * Windows 11 guest was seventeen processes with no reader among them — so every window paid the
     * walk on every damaged frame for nobody. It keeps its honest half here, the negative: when it
     * is false nobody is listening to anything. When it is true, what decides is this window's own
     * two facts — whether a client's event subscription covers it, which UI Automation says through
     * {@code IRawElementProviderAdviseEvents} on the root and says again when the subscription is
     * withdrawn; and whether a client asked for the root through {@code WM_GETOBJECT} within the
     * last {@link #ASKED_WINDOW_NANOS}, which is the one thing a client that reads without ever
     * subscribing does. Measured on the guest: with no reader the flag was true and neither fact
     * held; with NVDA attached the subscription arrived before the first frame.
     */
    @Override
    public boolean isListening() {
        boolean anyone = Uia.clientsAreListening();
        int standing = advised.get();
        long now = clock.getAsLong();
        boolean owed = owedAnEvent;
        boolean answer = listening(anyone, standing, lastAskedNanos, now, owed);
        if (UiaTrace.on()) {
            sayGate(answer, anyone, standing, now, owed);
        }
        return answer;
    }

    /**
     * The gate's answer, traced <b>when it changes</b> and not once per frame.
     *
     * <p>This is asked on the user-interface thread of every damaged frame, sixty times a second
     * on a window being read, and a line per frame would bury the raises it is there to explain.
     * What a diagnosis asks of this gate is when it opened and when it shut, which is exactly the
     * changes; the reason it gives is the whole of its input, the asked window's remainder
     * included, so the line after it says why it moved. The first call always writes one, because
     * a run that starts closed has to say so.
     */
    private void sayGate(boolean answer, boolean anyone, int standing, long now, boolean owed) {
        Boolean last = lastGateSaid;
        if (last != null && last == answer) {
            return;
        }
        lastGateSaid = answer;
        long left = ASKED_WINDOW_NANOS - (now - lastAskedNanos);
        UiaTrace.line("GATE", "listening=" + answer + " anyoneInTheSession=" + anyone
                + " advised=" + standing + " owedAnEvent=" + owed
                + " askedWindowLeftMs=" + (left <= 0 ? "0" : left / 1_000_000));
    }

    /**
     * What the gate last said through the trace, or {@code null} before it has said anything.
     * Written only while the trace is on, on the user-interface thread.
     */
    private Boolean lastGateSaid;

    /**
     * The gate's decision, as a function of the four facts so that a machine with no UI
     * Automation can still pin it.
     *
     * @param anyoneInTheSession the process-wide flag, whose {@code false} is the reliable half
     * @param standing           how many client subscriptions cover this window
     * @param askedNanos         when a client last asked for the root
     * @param now                the clock
     * @return whether a frame of this window is worth a walk
     */
    static boolean listening(boolean anyoneInTheSession, int standing, long askedNanos, long now) {
        return listening(anyoneInTheSession, standing, askedNanos, now, false);
    }

    /**
     * @param owedAnEvent whether a client asked and has not yet been told of one change
     * @return whether a frame of this window is worth a walk
     */
    static boolean listening(boolean anyoneInTheSession, int standing, long askedNanos, long now,
                             boolean owedAnEvent) {
        if (!anyoneInTheSession) {
            return false;
        }
        return standing > 0 || owedAnEvent || now - askedNanos < ASKED_WINDOW_NANOS;
    }

    /**
     * <p>Yes: a client that attached while this window was idle asked for a tree and got the empty
     * one, and nothing else will prompt a walk until something moves.
     */
    @Override
    public boolean needsPrimingPublish() {
        return true;
    }

    /**
     * <p>Yes, and this is the platform the question exists for: {@code WM_GETOBJECT} arrives
     * whenever a client decides to look at this window, which on the guest is 50 to 141 ms after the
     * bind and 300-500 ms before the first frame — and a client told there is no provider does not
     * ask a second time. See {@link #answerGetObject} for what that costs and how it was measured.
     */
    @Override
    public boolean needsRootBeforeTheFirstFrame() {
        return true;
    }

    /**
     * <p>The snapshot is swapped whole. A client reading on an RPC thread sees the previous tree or
     * the next one and never half of either, which is the property the whole record is built on.
     *
     * @param tree      the new snapshot
     * @param reentrant whether this publish happened inside a client's own call
     */
    @Override
    public void publish(AccessibleTree tree, boolean reentrant) {
        super.publish(tree, reentrant);
        if (!closed && tree.nodeCount() > 0) {
            OPEN.add(this);
        }
    }

    /** <p>And leaves the process's set of open bridges before the tree is dropped. */
    @Override
    public void detach() {
        OPEN.remove(this);
        super.detach();
    }

    /**
     * <p>Handed over, never raised here. This used to raise straight through on the thread the
     * scene drained on — the user-interface thread — on the belief that a raise returns without
     * waiting for a client, and the belief is false: measured with NVDA attached, a
     * property-changed raise waits for the reader's handler and its calls back into this provider,
     * 2.5&nbsp;ms median and one of 50&nbsp;ms, which is a frame's budget spent inside the
     * platform. So this offers to the bounded queue every bridge keeps and returns, and
     * {@link #raise} runs on a thread of this bridge's own, started the first time there is
     * something to raise — a window nobody reads starts no thread.
     *
     * @param event what moved
     */
    @Override
    public void emit(AccessibleEvent event) {
        if (closed) {
            return;
        }
        boolean queued = events.offer(event);
        // The two ways a re-announcement comes to be owed, both visible from here: this queue
        // collapsed (or had already collapsed and swallowed this event), and the model's own
        // collapse. Either way the frame's end has to be marked, because the tail that follows may
        // be nothing but structure -- or nothing at all.
        if (!queued || (event.type() == AccessibleEvent.Type.INVALIDATED && event.nodeId() == 0)) {
            frameEndOwed = true;
        }
        if (drain == null) {
            drain = Threads.daemon("limn-a11y-uia-drain", this::drainLoop);
        }
    }

    /**
     * <p>Marks the publish boundary an owed re-announcement is flushed at, and raises nothing
     * itself: this bridge raises on a thread of its own and the frame's end is a fact that thread
     * cannot see. It is handed over as a marker in the same queue the events went into, so it
     * arrives behind every event of the frame — which is what makes the re-announcement's place in
     * the tail an order rather than a race between the drain and the user-interface thread
     * ({@link #reannounce}).
     *
     * <p>Only a frame that could leave a re-announcement owed is marked ({@link #frameEndOwed}),
     * and only once a drain thread exists: a window nobody reads starts no thread here, and a
     * window being read ordinarily does not wake one per frame for a marker with nothing to flush.
     */
    @Override
    public void frameEnded() {
        freeTheRetired();
        boolean owed = frameEndOwed;
        frameEndOwed = false;
        if (owed && !closed && drain != null) {
            events.endFrame();
        }
    }

    /**
     * The drain thread's whole life: take, raise, until stopped. A collapse marker is a sweep of
     * the registry against the published tree — every element whose node has left is released,
     * which is what the swallowed {@code NODE_DESTROYED}s would have done one by one — followed by
     * one invalidate-everything raise on the root, and then, <b>at the tail's place</b>, the
     * re-announcement of the effective focus ({@link #reannounceOwed}) — before the first tail
     * event that is not a {@code STRUCTURE_CHANGED}, or at the frame's end when there is none.
     */
    private void drainLoop() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                AccessibleEvent event = events.take();
                if (event == UiaEvents.FRAME_END) {
                    // The frame that owed this marker is over and every event it emitted is
                    // already behind us, so the tail this re-announcement follows is over -- or
                    // had no event after its structure changes at all, which is what a collapse
                    // that moved nothing but the tree's shape leaves. Owed is never dropped.
                    // A caret and the selection move behind it are one field's, and the model
                    // emits them one after the other, so the pair does not outlive the frame that
                    // marked its end. Only a frame that could leave a debt is marked, which is
                    // where that bound holds: across an ordinary frame's end -- this bridge is
                    // handed nothing there -- a caret raised last still swallows a selection move
                    // for the same node in the next frame, exactly as before the marker existed
                    // (UiaBridgeTest.aMarkedFramesEndEndsTheCaretsPairingAndAnUnmarkedOnesDoesNot).
                    caretJustRaised = 0;
                    if (reannounceOwed != null) {
                        reannounce();
                    }
                    continue;
                }
                long caret = caretJustRaised;
                caretJustRaised = 0;
                if (caret != 0 && event.type() == AccessibleEvent.Type.TEXT_SELECTION_CHANGED
                        && event.nodeId() == caret) {
                    // The model names a caret move and a selection move of one field one after
                    // the other; UI Automation has one event for both (ADR 039 §2.4).
                    UiaWindow.say("TEXT_SELECTION_CHANGED for node " + caret
                            + " raised with its CARET_MOVED");
                    continue;
                }
                if (event == UiaEvents.COLLAPSE) {
                    sweepAndInvalidate();
                    reannounceOwed = "after this bridge's queue collapsed";
                } else if (event.type() == AccessibleEvent.Type.INVALIDATED
                        && event.nodeId() == 0) {
                    // The model's own collapse (§1.10): a publish wider than its budget, whose
                    // per-node events -- NODE_DESTROYED among them -- became this one event. The
                    // same sweep as this queue's, and the same re-announcement; the root-targeted
                    // INVALIDATED the sweep raises names the root and comes back through raise().
                    sweepAndInvalidate();
                    reannounceOwed = "after the model's INVALIDATED";
                } else {
                    if (reannounceOwed != null
                            && event.type() != AccessibleEvent.Type.STRUCTURE_CHANGED) {
                        // The tail's structure changes are over: decision 28's order is children
                        // first, then focus, cursor and selection (semantics 7).
                        reannounce();
                    }
                    raise(event);
                }
            }
        } catch (InterruptedException stopped) {
            // The user-interface thread is emptying the registry and asked this thread to leave
            // first. Whatever is still queued is about a tree that is going away with it, and so
            // is a re-announcement it owed.
        }
    }

    /**
     * The re-announcement a sweep left owed, raised now (settled 2026-09-15: every bridge
     * re-announces the effective focus after the model's {@code INVALIDATED} and after its own
     * queue collapse, <b>after</b> the tail's structure events and not before them).
     *
     * <p>Until 2026-09-15 it was raised the moment the sweep finished — before the
     * {@code STRUCTURE_CHANGED}s the model reserves outside its budget and sends next (children
     * first, then focus, cursor and selection). A reader told where the user is and then told the
     * shape of the tree under it re-reads and asks again; told the structure first, it does not.
     * Linux reconciles at the same place and macOS posts focus last in the frame; this is the third
     * bridge joining them.
     *
     * <p>Two collapses with no tail between them owe one re-announcement, not two: what the raise
     * pays for is the element the sweep may have released under the reader, and one raise after the
     * last sweep says it. Each raise waits for the reader's handler, so a second one is a frame's
     * budget spent saying what has just been said.
     *
     * <p><b>The second flush point is the frame's end, not an empty queue</b> (2026-09-16).
     * Until today {@link #drainLoop} tested {@code events.size() == 0} on this thread while the
     * user-interface thread was still offering the tail one event at a time, so a drain that
     * outran the producer flushed between the collapse and the first tail {@code STRUCTURE_CHANGED}
     * and re-announced early — the very order this javadoc is about, in the one case where nothing
     * kept the two threads in step. The boundary the model already marks does keep them in step:
     * {@link #frameEnded} is called once per frame after every event of that frame has been
     * emitted, and this bridge hands it over as {@link UiaEvents#FRAME_END} into the same queue the
     * events went into, so it arrives behind them however fast this thread runs.
     *
     * <p>The reason it was not taken blind was that a marker in a bounded queue can be swallowed by
     * that queue's own collapse, leaving the debt with nothing to flush it on a window whose scene
     * then goes still. {@link UiaEvents#endFrame} is what answers that: the marker ignores the
     * collapsed flag and collapses the queue rather than be dropped for want of room, so no frame
     * ends without a marker going in. A collapse is always inside a frame — it can only happen
     * while the scene is handing events over — and that frame's end follows it.
     *
     * <p><b>A collapse does clear a marker an earlier frame left waiting</b>, and that is not the
     * failure above: a debt is cleared by the raise that pays it and by nothing else, and the frame
     * whose collapse cleared the marker marks its own end (the offer it refused is one of the two
     * things {@link #emit} sets {@link #frameEndOwed} on), so the next marker the drain takes
     * flushes whatever is still owed. Pinned by
     * {@code UiaBridgeTest.aCollapseThatClearsAnEarlierFramesEndStillPaysTheDebtAtItsOwn}.
     *
     * <p><b>The Linux bridge takes the same marker on a different trade.</b>
     * {@code AtspiBridge#frameEnded} reconciles there for the case a tail of nothing but structure
     * signals leaves open, and nothing crosses a bounded queue to reach it: that bridge writes from
     * a writer thread whose work is already queued when the frame ends, so the marker is read on
     * the user-interface thread itself. Here it has to travel the queue whose collapse raises the
     * debt, which is why it travels it as a marker that a collapse cannot swallow. All three
     * bridges now answer the same semantics in the same order at the same boundary.
     */
    private void reannounce() {
        String cause = reannounceOwed;
        reannounceOwed = null;
        raiseFocus(cause, true);
    }

    /**
     * Stops and joins the drain thread, on the user-interface thread, before the registry is
     * touched by anyone else. A raise in flight is waited for: it holds an element the empty is
     * about to free, and the platform is inside it.
     */
    private void stopDrain() {
        Thread thread = drain;
        if (thread == null) {
            return;
        }
        drain = null;
        thread.interrupt();
        boolean interrupted = false;
        while (true) {
            try {
                thread.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        UiaWindow.say("drain stopped");
    }

    private void sweepAndInvalidate() {
        AccessibleTree tree = tree();
        int swept = 0;
        for (Long id : elements.ids()) {
            if (tree.indexOf(id) < 0 && elements.remove(id)) {
                swept++;
            }
        }
        UiaWindow.say("collapse: swept " + swept + " elements");
        if (tree.nodeCount() > 0) {
            raise(AccessibleEvent.of(AccessibleEvent.Type.INVALIDATED, tree.root().id()));
        }
    }

    /**
     * One event, raised on the drain thread.
     *
     * <p>{@code NODE_DESTROYED} raises nothing and releases this bridge's claim on the element: a
     * client still holding it gets {@code UIA_E_ELEMENTNOTAVAILABLE} from then on, which is what
     * such a client is promised, and a client that never asked for it has nothing to release.
     *
     * @param event what moved
     */
    private void raise(AccessibleEvent event) {
        if (event.type() == AccessibleEvent.Type.NODE_DESTROYED) {
            if (elements.remove(event.nodeId())) {
                UiaWindow.say("released element for destroyed node " + event.nodeId());
            }
            return;
        }
        if (event.type() == AccessibleEvent.Type.FOCUS_CHANGED
                || event.type() == AccessibleEvent.Type.ACTIVE_DESCENDANT_CHANGED
                || event.type() == AccessibleEvent.Type.WINDOW_ACTIVATED) {
            // The last of the three is ADR 039 §2.4's "focus change into the window": what the
            // user returns to is the window's effective focus, raised unless it is the one
            // already announced, which a deactivation forgot.
            raiseFocus(event.type().name(), false);
            return;
        }
        if (event.type() == AccessibleEvent.Type.WINDOW_DEACTIVATED) {
            // Nothing is raised: UI Automation follows the focus into whatever window took it.
            // What changes is the memory, so the return to this window is heard however little
            // moved while it was away; and nothing raised is nothing paid.
            ANNOUNCED.set(null);
            UiaWindow.say("WINDOW_DEACTIVATED for node " + event.nodeId()
                    + " raises nothing and forgets the announced focus");
            return;
        }
        if (event.type() == AccessibleEvent.Type.SELECTION_CHANGED) {
            raiseSelection(event);
            return;
        }
        if (event.type() == AccessibleEvent.Type.ANNOUNCEMENT) {
            raiseAnnouncement(event);
            return;
        }
        if (event.type() == AccessibleEvent.Type.STRUCTURE_CHANGED) {
            raiseStructure(event);
            return;
        }
        if (event.type() == AccessibleEvent.Type.VALUE_CHANGED) {
            raiseValue(event);
            return;
        }
        if (event.type() == AccessibleEvent.Type.MENU_OPENED
                || event.type() == AccessibleEvent.Type.MENU_CLOSED) {
            raiseMenu(event);
            return;
        }
        int eventId = switch (event.type()) {
            case INVOKED -> UiaIds.INVOKE_INVOKED;
            case WINDOW_OPENED -> UiaIds.WINDOW_OPENED;
            case WINDOW_CLOSED -> UiaIds.WINDOW_CLOSED;
            case TEXT_CHANGED -> UiaIds.TEXT_CHANGED;
            // A caret move is a selection move of no length to UI Automation, and both are the
            // one event (§2.4; settled unmapped-and-window-level-events: handled together).
            case CARET_MOVED, TEXT_SELECTION_CHANGED -> UiaIds.TEXT_SELECTION_CHANGED;
            case INVALIDATED -> UiaIds.LAYOUT_INVALIDATED;
            // The rest are property changes, which UI Automation takes through a call of its own.
            default -> 0;
        };
        if (event.type() == AccessibleEvent.Type.BOUNDS_CHANGED) {
            // Not raised, per node or in bulk (node 0), and said so for either rather than dropped
            // silently at node 0. UI Automation watches an HWND's own bounds and a client re-reads
            // a fragment's when it needs them; NVDA 2024.4.2 subscribes to no BoundingRectangle
            // change (readings/nvda-2024.4.2-uia.md §3) and handles LayoutInvalidated only for
            // Windows search suggestions (§6), while every raise waits for the reader's handler
            // (§13.28) -- during a scroll or a drag, one per frame for nobody.
            UiaWindow.say("unmapped " + event.type() + " for node " + event.nodeId());
            return;
        }
        UiaElement element = elements.peek(event.nodeId());
        if (element == null) {
            // Nothing has ever asked for this node, so no client is holding an element to be told
            // about. It will read whatever is current the first time it does ask.
            if (UiaTrace.on()) {
                UiaTrace.skipped(event.type().name(), event.nodeId(), "no-client-asked-for-it");
            }
            return;
        }
        int propertyId = 0;
        AccessibleNode node = null;
        if (eventId == 0) {
            AccessibleTree tree = tree();
            int index = tree.indexOf(event.nodeId());
            node = index < 0 ? null : tree.node(index);
            propertyId = changedProperty(event, node);
            if (propertyId == 0) {
                // Mapped to nothing on this platform: a state with no property of its own. (The
                // window's activation, BOUNDS_CHANGED and CARET_MOVED are handled above since
                // 2026-09-15.) Nothing is
                // raised, so nothing pays the change a client that asked is owed: only a raise
                // that reached the client may clear the flag.
                UiaWindow.say("unmapped " + event.type() + " for node " + event.nodeId());
                return;
            }
        }
        long started = raiseClock();
        long elapsedUs;
        if (eventId != 0) {
            int hresult = Uia.raiseAutomationEvent(element.pointer(), eventId);
            elapsedUs = microsSince(started);
            if (UiaTrace.on()) {
                UiaTrace.raised("UiaRaiseAutomationEvent", UiaTrace.event(eventId), tree(),
                        event.nodeId(), true, hresult);
            }
        } else {
            int hresult = raisePropertyChange(element, propertyId, event, node);
            int also = alsoChangedProperty(event, node);
            int alsoHresult = 0;
            if (also != 0) {
                alsoHresult = raisePropertyChange(element, also, event, node);
            }
            elapsedUs = microsSince(started);
            sayPropertyChange(event.nodeId(), propertyId, event.oldValue(), event.newValue(), node,
                    hresult);
            if (also != 0) {
                sayPropertyChange(event.nodeId(), also, event.oldValue(), event.newValue(), node,
                        alsoHresult);
            }
        }
        // The one change a client that asked was owed. From here it is its subscription, or a
        // fresh ask, that keeps this window read.
        owedAnEvent = false;
        if (event.type() == AccessibleEvent.Type.CARET_MOVED) {
            caretJustRaised = event.nodeId();
        }
        UiaWindow.say("raised " + event.type() + " for node " + event.nodeId() + " in "
                    + elapsedUs + " us on " + Thread.currentThread().getName());
    }

    /**
     * How long a raise took, <b>not counting what the trace spent writing</b>, after it or during
     * it.
     *
     * <p>Every raise site reads this the instant the platform call answers and before it says
     * anything, because a line can be a flushed write to a file when a guest run named one
     * (-Dlimn.a11y.uia.trace) and a flushed line is easily in the hundreds of microseconds — the
     * same order as the number itself. The measured "2.5 ms median, one of 50 ms" is read off these
     * notes, and an instrument that inflates the measurement it is read beside is worse than no
     * instrument.
     *
     * <p>Reading it early is not enough on its own, which is why the clock is
     * {@link #raiseClock}: with a client listening the platform calls this provider back on the
     * raising thread before the raise answers, and those calls write their lines inside the
     * interval.
     *
     * @param started a {@link #raiseClock} reading from before the call
     * @return the microseconds since, as the notes print them
     */
    private static long microsSince(long started) {
        return (raiseClock() - started) / 1_000;
    }

    /**
     * The clock a raise is timed on: the system's, less what this thread has spent writing the
     * trace, so it stands still while a line is being written.
     *
     * @return nanoseconds, meaningful only as a difference on one thread
     */
    private static long raiseClock() {
        return System.nanoTime() - UiaTrace.spentWriting();
    }

    /**
     * Where the user is, raised: {@code AutomationFocusChanged} on the element of the tree's
     * {@linkplain AccessibleTree#effectiveFocus() effective focus} as the snapshot has it now,
     * then, when the focus moved, a {@code HasKeyboardFocus} property change on the element it left
     * and on the one it reached.
     *
     * <p><b>On the effective focus, not on the event's node</b>, and read off the current tree:
     * NVDA 2024.4.2 queues the focus only if the sender answers {@code HasKeyboardFocus} true when
     * it reads it, live, after the event (readings/nvda-2024.4.2-uia.md §1), and that property is
     * answered from this same tree, so the raise and the answer always agree. A focused list, tree,
     * table or calendar is the widget; the effective focus is its cursor item, which is the only
     * thing NVDA 2024.4.2 speaks when a cursor moves (ElementSelected on an item is silent without
     * ControllerFor, §2 of that reading).
     *
     * <p><b>Minted if nobody holds it.</b> Every other event stays raised only for an element a
     * client asked for, because a client that never asked has nothing to be told about; a focus
     * subscriber hears focus anywhere in the window, and the row a cursor has just reached is
     * exactly the element no client has navigated to yet.
     *
     * <p><b>In the window that holds it.</b> A cursor resolved into a native popup's tree names a
     * node this tree does not hold, and its element is that window's: the raise goes through the
     * popup bridge's own element, under that bridge's guard.
     *
     * <p><b>Remembered, and not raised twice in a row.</b> One publish can name the same element
     * several times: a focus arriving on a table with a cursor is a {@code FOCUS_CHANGED} and an
     * {@code ACTIVE_DESCENDANT_CHANGED}, and a publish past the model's budget is an
     * {@code INVALIDATED} followed by both. Each raise waits for the reader's handler (2.5&nbsp;ms
     * median, up to 50 on this thread), and NVDA drops the repeat anyway. So a focus event naming
     * the element last announced in this process is skipped, while a {@code reannouncement} --
     * after the collapse and the sweep, which a client may have answered by re-reading -- raises
     * whatever it names. The memory is the process's, so a raise in another window makes the return
     * here heard; a deactivation forgets it, so the focus change into a window that is activated
     * again is raised.
     *
     * @param cause          what prompted it, for the trace: the event type, or the collapse it
     *                       follows
     * @param reannouncement whether this follows a collapse or the model's INVALIDATED, and is
     *                       raised even on the element already announced
     */
    /**
     * {@code MenuOpened} on a menu that entered the tree, minting its element, since no client has
     * asked for a node that has just arrived; it is what a Win32 menu raises as it pops up, and
     * what NVDA announces a menu by before its first row. {@code MenuClosed} on one that left,
     * only while a client still holds its element: the node is gone, and nothing would be minted
     * for it.
     */
    private void raiseMenu(AccessibleEvent event) {
        long nodeId = event.nodeId();
        long started = raiseClock();
        if (event.type() == AccessibleEvent.Type.MENU_OPENED) {
            long raised = raiseOnElement(nodeId, true, false,
                    element -> Uia.raiseAutomationEvent(element.pointer(), UiaIds.MENU_OPENED));
            if (UiaTrace.on() && raised != NOT_RAISED) {
                UiaTrace.raised("UiaRaiseAutomationEvent", UiaTrace.event(UiaIds.MENU_OPENED), tree(),
                        nodeId, true, hresultOf(raised));
            }
            UiaWindow.say("MenuOpened on node " + nodeId + (raised == NOT_RAISED ? " not raised" : "")
                    + " in " + microsSince(started) + " us");
            return;
        }
        UiaElement element = elements.peek(nodeId);
        if (element == null) {
            UiaWindow.say("MenuClosed for node " + nodeId + " not raised: no client holds it");
            return;
        }
        int hresult = Uia.raiseAutomationEvent(element.pointer(), UiaIds.MENU_CLOSED);
        UiaWindow.say("MenuClosed on node " + nodeId + " -> 0x" + Integer.toHexString(hresult)
                + " in " + microsSince(started) + " us");
    }

    private void raiseFocus(String cause, boolean reannouncement) {
        AccessibleTree tree = tree();
        long target = tree.effectiveFocus();
        if (target == 0) {
            ANNOUNCED.set(null);
            UiaWindow.say("no focus to raise for " + cause);
            return;
        }
        UiaBridge owner = tree.indexOf(target) >= 0 ? this : openBridgeHolding(target);
        if (owner == null) {
            ANNOUNCED.set(null);
            UiaWindow.say("focus on node " + target + " is in no open window for " + cause);
            return;
        }
        Announced now = new Announced(owner, target);
        Announced last = ANNOUNCED.get();
        if (!reannouncement && now.equals(last)) {
            UiaWindow.say("focus on node " + target + " already announced, not raised again for "
                    + cause);
            return;
        }
        long started = raiseClock();
        // Read before the raise, because the raise is what mints it: the trace's one answer to
        // "was this element already in a client's hands or made for this event".
        boolean held = UiaTrace.on() && owner.holdsElementFor(target);
        long raised = owner.raiseOnElement(target, true, owner != this, element ->
                Uia.raiseAutomationEvent(element.pointer(), UiaIds.AUTOMATION_FOCUS_CHANGED));
        long elapsedUs = microsSince(started);
        if (raised == NOT_RAISED) {
            UiaWindow.say("focus on node " + target + " has no element for " + cause);
            return;
        }
        if (UiaTrace.on()) {
            UiaTrace.raised("UiaRaiseAutomationEvent",
                    UiaTrace.event(UiaIds.AUTOMATION_FOCUS_CHANGED), owner.tree(), target, held,
                    hresultOf(raised));
        }
        ANNOUNCED.set(now);
        // A raise that reached the platform: the one change a client that asked was owed.
        owedAnEvent = false;
        UiaWindow.say("raised " + cause + " for node " + target
                + (owner != this ? " in another window" : "") + " in " + elapsedUs + " us on "
                + Thread.currentThread().getName());
        if (!now.equals(last)) {
            if (last != null) {
                raiseKeyboardFocus(last, false);
            }
            raiseKeyboardFocus(now, true);
        }
    }

    /**
     * The {@code HasKeyboardFocus} property change on one side of a focus move, raised only on an
     * element a client holds (the arriving one always is: the focus change just minted it) and
     * whose node is still in its tree.
     */
    private void raiseKeyboardFocus(Announced side, boolean has) {
        UiaBridge owner = side.owner();
        long raised = owner.raiseOnElement(side.nodeId(), false, owner != this, element ->
                raisePropertyChange(element, UiaIds.HAS_KEYBOARD_FOCUS, !has, has, null));
        if (raised != NOT_RAISED) {
            // Outside the raise, which held the owner's guard when the cursor is in another
            // window, and against the owner's tree, which is the one holding the node.
            owner.sayPropertyChange(side.nodeId(), UiaIds.HAS_KEYBOARD_FOCUS, !has, has, null,
                    hresultOf(raised));
            UiaWindow.say("raised HasKeyboardFocus " + has + " for node " + side.nodeId());
        }
    }

    /**
     * What {@link #raiseOnElement} answers when no raise ran at all, which is not an
     * {@code HRESULT} and must not be read as one.
     */
    static final long NOT_RAISED = 0;

    /**
     * The bit an answer carries over its {@code HRESULT} to say the raise ran.
     *
     * <p>The answer is sixty-four bits wide for exactly this: an {@code HRESULT} uses all
     * thirty-two of its own — {@code S_OK} is {@code 0} and a failure is negative — so there is no
     * spare value in an {@code int} to mean "it did not run". With the bit above them, every
     * {@code HRESULT} travels back whole and {@link #NOT_RAISED} collides with none of them.
     */
    private static final long RAN = 1L << 32;

    /**
     * @param hresult what the platform answered
     * @return the answer of a raise that ran
     */
    static long ran(int hresult) {
        return RAN | (hresult & 0xFFFF_FFFFL);
    }

    /**
     * @param answer what {@link #raiseOnElement} gave back, which must not be {@link #NOT_RAISED}
     * @return the {@code HRESULT} inside it
     */
    static int hresultOf(long answer) {
        return (int) answer;
    }

    /**
     * Runs a raise on this bridge's element for a node.
     *
     * <p><b>The {@code HRESULT} travels back on the caller's own stack</b>, which is why the answer
     * is not a boolean. It was a volatile field until 2026-09-16, read by {@link #raiseFocus} after
     * the guard around the write had been released: two windows' drain threads raising a focus into
     * the same popup bridge could interleave between the write and the read, and the
     * trace would then print the other thread's number — in exactly the case the field was
     * introduced for, on the one column the next guest run is told to grep first.
     *
     * @param nodeId            a node of this bridge's tree
     * @param mint              whether to mint the element when no client holds it
     * @param fromAnotherWindow whether another window's drain thread is the caller, which takes
     *                          this bridge's guard so the whole-registry empty waits for it
     * @param raise             the platform call
     * @return {@link #ran} of what the platform answered, or {@link #NOT_RAISED} when the node has
     *         left, the element is not held and was not to be minted, or (from another window) this
     *         bridge is closing
     */
    private long raiseOnElement(long nodeId, boolean mint, boolean fromAnotherWindow,
                                java.util.function.ToIntFunction<UiaElement> raise) {
        if (!fromAnotherWindow) {
            return raiseOnElementUnguarded(nodeId, mint, raise);
        }
        // The caller says its own lines once this has answered, but the platform calls this
        // provider back on this thread while the raise is in flight, and those calls say theirs
        // there and then: under the guard, where a write to the trace's file would stand between
        // the user-interface thread and its next frame. Held until the guard is let go.
        boolean holding = UiaTrace.hold();
        try {
            synchronized (vendGuard) {
                return !closed && OPEN.contains(this)
                        ? raiseOnElementUnguarded(nodeId, mint, raise) : NOT_RAISED;
            }
        } finally {
            UiaTrace.release(holding);
        }
    }

    private long raiseOnElementUnguarded(long nodeId, boolean mint,
                                         java.util.function.ToIntFunction<UiaElement> raise) {
        if (tree().indexOf(nodeId) < 0) {
            return NOT_RAISED;
        }
        UiaElement element = mint ? elementOf(nodeId) : elements.peek(nodeId);
        if (element == null) {
            return NOT_RAISED;
        }
        int hresult = raise.applyAsInt(element);
        owedAnEvent = false;
        return ran(hresult);
    }

    /**
     * What one container's {@code SELECTION_CHANGED} raises, as {@code {eventId, nodeId}} pairs in
     * order: {@code Selection_Invalidated} on the container when more than
     * {@link UiaIds#INVALIDATE_LIMIT} members entered and left it; otherwise, in a container that
     * selects one, {@code ElementSelected} on the member that entered, and
     * {@code ElementRemovedFromSelection} on each that left when none entered; in a container that
     * selects many, {@code ElementAddedToSelection} on each member that entered and
     * {@code ElementRemovedFromSelection} on each that left. Replaces the single
     * {@code ElementSelected} this bridge raised on the container itself, which is an item event
     * raised on something that is not an item.
     *
     * <p>A decision only: which of them reaches a client is {@link #raiseSelection}'s held-element
     * gate. NVDA 2024.4.2 speaks none of them for a generic item (readings/nvda-2024.4.2-uia.md §2:
     * ElementSelected needs the focus's ControllerFor, the other two map to a state change on a
     * non-focus object); what it speaks as the cursor moves is the focus change. The events are
     * raised for the clients that do subscribe to selection.
     *
     * @param event a {@code SELECTION_CHANGED}
     * @return the raises, container first when it is bulk
     */
    static List<long[]> selectionRaises(AccessibleEvent event) {
        List<Long> added = event.addedMembers();
        List<Long> removed = event.removedMembers();
        List<long[]> raises = new ArrayList<>();
        if (added.size() + removed.size() > UiaIds.INVALIDATE_LIMIT) {
            raises.add(new long[] {UiaIds.SELECTION_INVALIDATED, event.nodeId()});
            return raises;
        }
        if (!event.multiSelectable() && added.size() == 1) {
            raises.add(new long[] {UiaIds.SELECTION_ITEM_ELEMENT_SELECTED, added.get(0)});
            return raises;
        }
        for (long member : added) {
            raises.add(new long[] {UiaIds.SELECTION_ITEM_ELEMENT_ADDED_TO_SELECTION, member});
        }
        for (long member : removed) {
            raises.add(new long[] {UiaIds.SELECTION_ITEM_ELEMENT_REMOVED_FROM_SELECTION, member});
        }
        return raises;
    }

    /**
     * Raises {@link #selectionRaises} for the elements a client holds, and nothing for the rest:
     * the member that just entered a selection is not minted for it, because a client that never
     * asked for it reads its selected state when it does, and a member that left the tree has no
     * element left to raise on.
     */
    private void raiseSelection(AccessibleEvent event) {
        boolean anything = false;
        for (long[] raise : selectionRaises(event)) {
            UiaElement element = elements.peek(raise[1]);
            if (element == null) {
                continue;
            }
            long started = raiseClock();
            int hresult = Uia.raiseAutomationEvent(element.pointer(), (int) raise[0]);
            long elapsedUs = microsSince(started);
            if (UiaTrace.on()) {
                UiaTrace.raised("UiaRaiseAutomationEvent", UiaTrace.event((int) raise[0]), tree(),
                        raise[1], true, hresult);
            }
            anything = true;
            UiaWindow.say("raised SELECTION_CHANGED as event " + raise[0] + " for node " + raise[1]
                    + " of container " + event.nodeId() + " in " + elapsedUs + " us on "
                    + Thread.currentThread().getName());
        }
        if (anything) {
            owedAnEvent = false;
        } else {
            UiaWindow.say("SELECTION_CHANGED of container " + event.nodeId()
                    + " reached no held element");
        }
    }

    /**
     * {@code {kind, processing}} for an announcement: kind {@code Other}, because the model says
     * nothing of what an announcement is about; processing by politeness. {@code ASSERTIVE}
     * interrupts, which is {@code ImportantMostRecent}: NVDA 2024.4.2 cancels its speech first for
     * {@code MostRecent} and {@code ImportantMostRecent} and queues the others
     * (readings/nvda-2024.4.2-uia.md §4), and an interruption is important. {@code POLITE} waits,
     * which is {@code All}: queued, none dropped for a later one. The enumerators were read on the
     * guest 2026-09-13 ({@link UiaIds#NOTIFICATION_KIND_OTHER}).
     *
     * <p><b>The pairing itself is a choice and not a reading</b>, which the phase-3 critic listed
     * among the constants this bridge added without one. What the guest settled is the five kinds
     * and the six processings and their numbers; what no reading settles is which of them two model
     * politenesses become, because the model's {@code Politeness} has no counterpart on the
     * platform and no native control was found raising a notification to be copied. The reasoning
     * is the one above, argued from the reader's own handler rather than from a provider: of the
     * five kinds, four claim the announcement is about an item added, an item removed, an action
     * completed or an action aborted, and the model asserts none of those, so {@code Other} is the
     * only kind that is not a claim; and of the six processings, the two that cancel speech are
     * where {@code ASSERTIVE}'s promise to interrupt can be kept, the important one because an
     * interruption is by definition important. Phase 5 hears what NVDA does with each.
     *
     * @param politeness the announcement's
     * @return the kind and the processing, in that order
     */
    static int[] notificationFor(Accessible.Politeness politeness) {
        return new int[] {UiaIds.NOTIFICATION_KIND_OTHER, switch (politeness) {
            case POLITE -> UiaIds.NOTIFICATION_PROCESSING_ALL;
            case ASSERTIVE -> UiaIds.NOTIFICATION_PROCESSING_IMPORTANT_MOST_RECENT;
        }};
    }

    /**
     * An announcement, raised with {@code UiaRaiseNotificationEvent} on the root's element, minted if
     * no client holds it. It was mapped to the notification event id and then
     * dropped, because the model names no node for it (node {@code 0}) and nothing held one; and
     * {@code UiaRaiseAutomationEvent}, which it would have gone through, carries no text.
     *
     * <p>On the root because an announcement belongs to the window, and NVDA 2024.4.2 takes a
     * notification from any element that resolves to a window handle, speaking it while its focus
     * is in this process (readings/nvda-2024.4.2-uia.md §4); the root is the element whose host
     * provider is the HWND's. The activity id is empty, as WinForms' own
     * {@code AccessibleObject.RaiseAutomationNotification} passes it (read as IL 2026-09-15,
     * readings/windows-dump-uia-provider-conventions.txt §4).
     */
    private void raiseAnnouncement(AccessibleEvent event) {
        AccessibleTree tree = tree();
        if (tree.nodeCount() == 0) {
            UiaWindow.say("ANNOUNCEMENT with no tree to raise it on");
            return;
        }
        if (!Uia.canRaiseNotifications() && Uia.isAvailable()) {
            UiaWindow.say("ANNOUNCEMENT not raised: this UI Automation has no notification event");
            return;
        }
        boolean held = UiaTrace.on() && holdsElementFor(tree.root().id());
        UiaElement root = elementOf(tree.root().id());
        if (root == null) {
            return;
        }
        String text = event.newValue() instanceof String said ? said : "";
        int[] how = notificationFor(event.politeness());
        long display = UiaStrings.system().allocate(text);
        long activity = UiaStrings.system().allocate("");
        long started = raiseClock();
        int hresult;
        long elapsedUs;
        try {
            hresult = Uia.raiseNotificationEvent(root.pointer(), how[0], how[1], display, activity);
            elapsedUs = microsSince(started);
        } finally {
            UiaStrings.free(display);
            UiaStrings.free(activity);
        }
        owedAnEvent = false;
        if (UiaTrace.on()) {
            UiaTrace.raised("UiaRaiseNotificationEvent",
                    UiaTrace.event(UiaIds.NOTIFICATION) + ' ' + UiaTrace.notification(how[0], how[1])
                            + " said=" + UiaTrace.text(text),
                    tree, tree.root().id(), held, hresult);
        }
        UiaWindow.say("raised ANNOUNCEMENT kind " + how[0] + " processing " + how[1]
                + " on the root " + tree.root().id() + " -> 0x" + Integer.toHexString(hresult)
                + " in " + elapsedUs + " us on " + Thread.currentThread().getName());
    }

    /**
     * What one parent's {@code STRUCTURE_CHANGED} raises, as {@code {type, raisedOn, runtimeIdOf}}
     * node triples in order, the shape the platform's own
     * {@code AutomationPeer.UpdateChildrenInternal} raises, read as IL on the guest 2026-09-15
     * (readings/windows-dump-uia-provider-conventions.txt §3): when more children entered and left
     * than the limit, one change on the parent with the parent's runtime id,
     * {@code ChildrenBulkRemoved} when none entered, {@code ChildrenBulkAdded} when none left,
     * {@code ChildrenInvalidated} when both; otherwise {@code ChildRemoved} on the parent with each
     * removed child's runtime id, then {@code ChildAdded} on each added child with its own. The
     * limit is the platform's: {@link UiaIds#ITEMS_INVALIDATE_LIMIT} for a container of items (a
     * list, tree, table or grid: a node with a selection or a table facet), which is what
     * {@code ItemsControlAutomationPeer} passes, else {@link UiaIds#INVALIDATE_LIMIT}. A publish
     * that moved surviving children adds one {@code ChildrenReordered} on the parent with the
     * parent's own runtime id. {@code UpdateChildrenInternal} has no case for a move; the shape is
     * the one the platform's client-side proxies raise it in, read in the same listing (§3):
     * {@code EventManager.HandleStructureChangedEventWindow} raises {@code ChildrenReordered} (5)
     * on its element with that element's own {@code MakeRuntimeId()}, for WinEvent 32772, and
     * {@code MSAAEventDispatcher.MaybeFireStructureChangeEvent}'s default branch raises it on the
     * provider made for the event's object with that provider's own runtime id. That the element
     * such a proxy raises it on is the container whose children moved rests on 32772 being the
     * Win32 reorder event, a header name not read on the guest.
     *
     * <p>The per-child raises up to the limit depart from the Windows brief's wording
     * ("ChildrenBulkAdded/Removed for coalesced"): the model coalesces per parent per publish, and
     * the platform's own peer raises a coalesced change of few children as single
     * {@code ChildAdded}/{@code ChildRemoved} events, so this follows the peer.
     *
     * @param event          a {@code STRUCTURE_CHANGED}
     * @param itemsContainer whether its parent is a container of items
     * @return the raises
     */
    static List<long[]> structureRaises(AccessibleEvent event, boolean itemsContainer) {
        List<AccessibleEvent.Child> added = event.addedChildren();
        List<AccessibleEvent.Child> removed = event.removedChildren();
        long parent = event.nodeId();
        List<long[]> raises = new ArrayList<>();
        int limit = itemsContainer ? UiaIds.ITEMS_INVALIDATE_LIMIT : UiaIds.INVALIDATE_LIMIT;
        if (added.size() + removed.size() > limit) {
            int type = added.isEmpty() ? UiaIds.STRUCTURE_CHANGE_CHILDREN_BULK_REMOVED
                    : removed.isEmpty() ? UiaIds.STRUCTURE_CHANGE_CHILDREN_BULK_ADDED
                    : UiaIds.STRUCTURE_CHANGE_CHILDREN_INVALIDATED;
            raises.add(new long[] {type, parent, parent});
        } else {
            for (AccessibleEvent.Child child : removed) {
                raises.add(new long[] {UiaIds.STRUCTURE_CHANGE_CHILD_REMOVED, parent, child.id()});
            }
            for (AccessibleEvent.Child child : added) {
                raises.add(new long[] {UiaIds.STRUCTURE_CHANGE_CHILD_ADDED, child.id(), child.id()});
            }
        }
        if (!event.reorderedChildren().isEmpty()) {
            raises.add(new long[] {UiaIds.STRUCTURE_CHANGE_CHILDREN_REORDERED, parent, parent});
        }
        return raises;
    }

    /**
     * Raises {@link #structureRaises} through {@code UiaRaiseStructureChangedEvent}, when a client
     * holds the parent's element: a client that never asked for the parent holds nothing its
     * children could have changed under, and reads them when it does ask. With the parent held, an
     * added child's element is minted for its {@code ChildAdded}, as the platform's peer raises it
     * on the child's own provider; a removed child's runtime id is still its identifier's. It was
     * {@code UiaRaiseAutomationEvent} with the structure-changed id before, which carries neither a
     * type nor a runtime id, and dropped whenever the parent was unheld. NVDA 2024.4.2 subscribes
     * to no structure change (readings/nvda-2024.4.2-uia.md §5); the event is for the clients that
     * do.
     */
    private void raiseStructure(AccessibleEvent event) {
        UiaElement parent = elements.peek(event.nodeId());
        if (parent == null) {
            UiaWindow.say("STRUCTURE_CHANGED of node " + event.nodeId() + " reached no held element");
            return;
        }
        AccessibleTree tree = tree();
        AccessibleNode parentNode = tree.find(event.nodeId());
        boolean items = parentNode != null
                && (parentNode.selection() != null || parentNode.table() != null);
        long runtimeId = MemoryUtil.nmemAllocChecked(3L * Integer.BYTES);
        try {
            for (long[] raise : structureRaises(event, items)) {
                boolean held = UiaTrace.on()
                        && (raise[1] == event.nodeId() || holdsElementFor(raise[1]));
                UiaElement on = raise[1] == event.nodeId() ? parent : elementOf(raise[1]);
                if (on == null) {
                    continue;
                }
                int[] id = UiaFragment.runtimeId(raise[2]);
                for (int i = 0; i < id.length; i++) {
                    MemoryUtil.memPutInt(runtimeId + (long) i * Integer.BYTES, id[i]);
                }
                long started = raiseClock();
                int hresult = Uia.raiseStructureChangedEvent(on.pointer(), (int) raise[0],
                        runtimeId, id.length);
                long elapsedUs = microsSince(started);
                // Paid before the trace says so, as every other raise here pays it: a reader of
                // the trace (a test on another thread) must not find the line with the debt open.
                owedAnEvent = false;
                if (UiaTrace.on()) {
                    UiaTrace.raised("UiaRaiseStructureChangedEvent",
                            UiaTrace.event(UiaIds.STRUCTURE_CHANGED) + ' '
                                    + UiaTrace.structureChange((int) raise[0])
                                    + " runtimeIdOf=" + raise[2],
                            tree, raise[1], held, hresult);
                }
                UiaWindow.say("raised STRUCTURE_CHANGED as type " + raise[0] + " on node " + raise[1]
                        + " with the runtime id of node " + raise[2] + " -> 0x"
                        + Integer.toHexString(hresult) + " in " + elapsedUs + " us on "
                        + Thread.currentThread().getName());
            }
        } finally {
            MemoryUtil.nmemFree(runtimeId);
        }
    }

    /**
     * This bridge's fragment pointer for a node, handed to another window's {@code GetFocus} on
     * that window's RPC thread, under this bridge's guard: the element is minted,
     * found and referenced while the whole-registry empty cannot run, and not at all once this
     * bridge has left the open set, which its detach does before it empties.
     *
     * <p>Since 2026-09-15 it also hands over the <b>simple</b> interface, for an element-valued
     * relation property whose target lives here: {@code ControllerFor} on the opener of a
     * native popup names the popup's root, and the property declares
     * {@code IRawElementProviderSimple**}.
     *
     * <p>One caller does not wait for the guard: an answer thread ({@link UiaAnswerThread}) while
     * this bridge empties, which the user-interface thread holding the guard may be waiting on.
     *
     * @param nodeId a node of this bridge's tree
     * @param iface  which of the node's interfaces the caller's out parameter declares
     * @return the pointer, referenced for the caller, or {@code 0} once this bridge is closing or
     *         the node has left, or to an answer thread while this bridge empties
     */
    private long handOverFromAnotherWindow(long nodeId, UiaInterfaces.Vtable iface) {
        if (emptying && UiaAnswerThread.isAnswerThread()) {
            // The user-interface thread holds the guard, inside this bridge's empty, and may be
            // the very thread waiting on this one: a WM_GETOBJECT for another window, let in by
            // the empty's pumping calls and handed over from here. Waiting would hold that window
            // to the hand-over's bound and then answer it nothing; the element is in a registry
            // being emptied, so none is handed over now.
            return 0;
        }
        synchronized (vendGuard) {
            if (closed || !OPEN.contains(this)) {
                return 0;
            }
            return handOver(nodeId, iface);
        }
    }

    /** @return the guard another window's entries take; for the test that pins that they do */
    Object vendGuardForTests() {
        return vendGuard;
    }

    /**
     * @param nodeId a node identifier
     * @return another open bridge whose published tree holds it, or {@code null}
     */
    private UiaBridge openBridgeHolding(long nodeId) {
        for (UiaBridge other : OPEN) {
            if (other != this && other.tree().indexOf(nodeId) >= 0) {
                return other;
            }
        }
        return null;
    }

    /**
     * Whether a node of this tree is where the user is: this tree's effective focus, or the cursor
     * another open window's focused node resolved into this tree. What
     * {@code HasKeyboardFocus} answers, so that it agrees with {@link #raiseFocus}.
     *
     * @param nodeId a node of this bridge's tree
     * @return whether it has the keyboard, as UI Automation means it
     */
    private boolean hasKeyboardFocus(long nodeId) {
        AccessibleTree tree = tree();
        if (nodeId == 0 || tree.indexOf(nodeId) < 0) {
            return false;
        }
        if (tree.effectiveFocus() == nodeId) {
            return true;
        }
        for (UiaBridge other : OPEN) {
            if (other != this && other.cursorInto(tree) == nodeId) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return the first node of this tree another open window's effective focus names, or
     *         {@code 0}; what this window's {@code GetFocus} answers when nothing of its own is
     *         focused
     */
    private long cursorFromAnotherWindow() {
        AccessibleTree tree = tree();
        for (UiaBridge other : OPEN) {
            long cursor = other == this ? 0 : other.cursorInto(tree);
            if (cursor != 0) {
                return cursor;
            }
        }
        return 0;
    }

    /**
     * @param theirs another window's published tree
     * @return this bridge's effective focus when it lives in that tree and not in this one, else
     *         {@code 0}
     */
    private long cursorInto(AccessibleTree theirs) {
        AccessibleTree mine = tree();
        long cursor = mine.effectiveFocus();
        return cursor != 0 && mine.indexOf(cursor) < 0 && theirs.indexOf(cursor) >= 0 ? cursor : 0;
    }

    /** @return the node the last focus change in this process was raised on, or 0; for tests */
    static long announcedFocusForTests() {
        Announced last = ANNOUNCED.get();
        return last == null ? 0 : last.nodeId();
    }

    /**
     * A value that moved, raised as the property of each pattern the node vends that it moved on,
     * only for an element a client holds.
     *
     * <p>Until 2026-09-15 one property was raised, {@code RangeValue.Value} whenever the node had a
     * number, so a node vending both patterns -- a spinner's "07:30", a date segment's "empty" --
     * never told a client its {@code Value} string moved, and a change of the text alone (a segment
     * filled with its minimum) was raised as a number that had not moved. NVDA 2024.4.2 reads a
     * control's value from {@code Value} when it vends both and maps both properties to its
     * {@code valueChange} (readings/nvda-2024.4.2-uia.md §3).
     *
     * <p>The old string goes as an empty variant: the model's event carries the two numbers and not
     * the text, and a COM client's {@code HandlePropertyChangedEvent} receives the new value alone
     * (sender, propertyId, newValue: UIAutomationCore.dll's type library, read 2026-09-13,
     * readings/windows-dump-uia-typelib-all-members.txt).
     *
     * @param event the {@code VALUE_CHANGED}
     */
    private void raiseValue(AccessibleEvent event) {
        UiaElement element = elements.peek(event.nodeId());
        if (element == null) {
            // As every property change: nothing asked for this node, so nothing is told.
            if (UiaTrace.on()) {
                UiaTrace.skipped(event.type().name(), event.nodeId(), "no-client-asked-for-it");
            }
            return;
        }
        AccessibleTree tree = tree();
        int index = tree.indexOf(event.nodeId());
        AccessibleNode node = index < 0 ? null : tree.node(index);
        int[] properties = valueRaises(event, tree, node);
        if (properties.length == 0) {
            // Nothing a vended pattern carries moved (a bare number's emptiness), or the node has
            // gone: nothing raised, so nothing pays the event an ask is owed.
            UiaWindow.say("unmapped " + event.type() + " for node " + event.nodeId()
                    + ": no vended pattern's property moved");
            return;
        }
        long started = raiseClock();
        StringBuilder raised = new StringBuilder();
        // The two values each property was raised with, kept so that the lines can be said after
        // the raises rather than between them (sayPropertyChange).
        Object[] from = new Object[properties.length];
        Object[] to = new Object[properties.length];
        int[] hresults = new int[properties.length];
        for (int at = 0; at < properties.length; at++) {
            boolean text = properties[at] == UiaIds.VALUE_VALUE;
            from[at] = text ? null : event.oldValue();
            to[at] = text ? valueString(node) : event.newValue();
            hresults[at] = raisePropertyChange(element, properties[at], from[at], to[at], node);
        }
        long elapsedUs = microsSince(started);
        for (int at = 0; at < properties.length; at++) {
            sayPropertyChange(event.nodeId(), properties[at], from[at], to[at], node, hresults[at]);
            raised.append(raised.length() == 0 ? "" : ", ").append(properties[at]);
        }
        owedAnEvent = false;
        UiaWindow.say("raised " + event.type() + " for node " + event.nodeId() + " as [" + raised
                + "] in " + elapsedUs + " us on " + Thread.currentThread().getName());
    }

    /**
     * The properties a {@code VALUE_CHANGED} raises, in order: {@code RangeValue.Value} where the
     * node vends RangeValue and the event's number moved, then {@code Value.Value} wherever the node
     * vends Value.
     *
     * <p>A number that did not move means the text or the emptiness did (the model raises the event
     * for nothing else since 2026-09-14), so RangeValue, which carries only the number, is not
     * raised. The Value string is raised even when the number moved and the text happened not to,
     * because the event carries no text to compare: a Value vended from a value facet is the
     * number's spoken form, which moves with it.
     *
     * <p><b>That last half is a choice and not a reading</b>, listed by the phase-3 critic among
     * this bridge's mappings that no guest settled. Nothing was read saying whether a provider
     * whose number moved should also raise {@code Value.Value}; what was read is that NVDA 2024.4.2
     * reads a control's value from {@code Value} when it vends both patterns and maps both
     * properties to its one {@code valueChange} (readings/nvda-2024.4.2-uia.md §3). The reasoning
     * is that the event carries the two numbers and no text, so the alternative — raising
     * {@code Value.Value} only when the text is known to have moved — cannot be computed from what
     * the model sends, and the failure modes are not symmetric: a redundant raise costs one reader
     * handler, while a missing one leaves a spinner's "07:30" spoken as whatever it said before.
     * Phase 5 hears whether a spinner step is spoken once or twice.
     *
     * @param event the {@code VALUE_CHANGED}
     * @param tree  the tree the node is read from
     * @param node  the node, or {@code null} when it has left the tree
     * @return the property ids, empty when nothing is raised
     */
    static int[] valueRaises(AccessibleEvent event, AccessibleTree tree, AccessibleNode node) {
        if (node == null) {
            return new int[0];
        }
        boolean numberMoved = !(event.oldValue() instanceof Number before
                && event.newValue() instanceof Number after
                && Double.compare(before.doubleValue(), after.doubleValue()) == 0);
        boolean range = numberMoved && UiaPatterns.supports(tree, node, UiaIds.RANGE_VALUE_PATTERN);
        boolean string = UiaPatterns.supports(tree, node, UiaIds.VALUE_PATTERN);
        int[] properties = new int[(range ? 1 : 0) + (string ? 1 : 0)];
        int at = 0;
        if (range) {
            properties[at++] = UiaIds.RANGE_VALUE_VALUE;
        }
        if (string) {
            properties[at] = UiaIds.VALUE_VALUE;
        }
        return properties;
    }

    /** @return what {@code Value.get_Value} answers for the node now */
    private static String valueString(AccessibleNode node) {
        String value = node.text() != null ? node.text().text()
                : node.value() != null ? node.value().text() : null;
        return value == null ? "" : value;
    }

    /**
     * A property that moved, which UI Automation is told about with both values.
     *
     * <p><b>Which property depends on the node and not only on the event</b>: a state that moved is
     * whichever property carries that state — a check mark is the toggle pattern's, an enabled flag
     * is the element's own — so a state this bridge has no property for is not raised rather than
     * raised as something else. (A value that moved is {@link #raiseValue}'s, since 2026-09-15.)
     *
     * <p>Both values are written into {@code VARIANT}s allocated for the call and freed after it.
     * A string among them is a {@code BSTR} the callee reads and does not keep, which is the one
     * case where this bridge frees a string it allocated.
     *
     * @param element    the element a client holds for the node
     * @param propertyId the property {@link #changedProperty} chose; never {@code 0} here
     * @param event      what moved
     * @param node       the node it moved on, or {@code null} when it has left the tree
     * @return the {@code HRESULT}
     */
    private int raisePropertyChange(UiaElement element, int propertyId, AccessibleEvent event,
                                    AccessibleNode node) {
        return raisePropertyChange(element, propertyId, event.oldValue(), event.newValue(), node);
    }

    /** The same, with the two values given.
     *
     *  <p><b>It says nothing itself</b>; {@link #sayPropertyChange} is the other half and every
     *  caller runs it once the raise is done. See there for why the two are apart.
     *
     *  @return the {@code HRESULT} */
    private int raisePropertyChange(UiaElement element, int propertyId, Object oldValue,
                                    Object newValue, AccessibleNode node) {
        long before = MemoryUtil.nmemCallocChecked(1, UiaVariant.SIZE);
        long after = MemoryUtil.nmemCallocChecked(1, UiaVariant.SIZE);
        try {
            java.nio.ByteBuffer oldOne = MemoryUtil.memByteBuffer(before, UiaVariant.SIZE);
            java.nio.ByteBuffer newOne = MemoryUtil.memByteBuffer(after, UiaVariant.SIZE);
            write(oldOne, propertyId, changedValue(propertyId, oldValue, node));
            write(newOne, propertyId, changedValue(propertyId, newValue, node));
            int hresult = Uia.raisePropertyChangedEvent(element.pointer(), propertyId,
                    before, after);
            freeIfString(oldOne);
            freeIfString(newOne);
            return hresult;
        } finally {
            MemoryUtil.nmemFree(before);
            MemoryUtil.nmemFree(after);
        }
    }

    /**
     * Says that a property change was raised: the {@code RAISE} line and the bridge's own note.
     *
     * <p><b>Apart from the raise, because a line can be a flushed write to a file and the raise can
     * be under a lock.</b> {@code raiseKeyboardFocus} reaches the platform through
     * {@link #raiseOnElement} with {@code fromAnotherWindow} set, which holds the popup bridge's
     * {@code vendGuard} — and the whole-registry empty takes that same guard on the user-interface
     * thread. With the lines written inside the raise, as they were until 2026-09-16, turning the
     * trace on put a flushed disk write inside that guard and the user-interface thread could wait
     * behind it. Everything a line needs is known once the raise has answered, so nothing is lost
     * by saying it afterwards.
     *
     * <p>Described against the tree of the bridge that <em>owns</em> the node, which is why the
     * node arrives as an identifier rather than as the element: a {@code HasKeyboardFocus} change
     * on a cursor that resolved into a native popup is raised on that window's element, and this
     * bridge's own tree would have called the node gone.
     *
     * @param nodeId     the node the change was raised on, of this bridge's tree
     * @param propertyId the property
     * @param oldValue   the model's value before, as the raise was given it
     * @param newValue   and after
     * @param node       the node it moved on, or {@code null} when it has left the tree
     * @param hresult    what the raise answered
     */
    private void sayPropertyChange(long nodeId, int propertyId, Object oldValue, Object newValue,
                                   AccessibleNode node, int hresult) {
        if (UiaTrace.on()) {
            // Always held: this bridge raises a property change only on an element a client
            // already asked for, and the one raise that mints -- the focus change -- says so
            // on its own line.
            UiaTrace.raised("UiaRaiseAutomationPropertyChangedEvent",
                    UiaTrace.property(propertyId)
                            + " from=" + UiaTrace.value(changedValue(propertyId, oldValue, node))
                            + " to=" + UiaTrace.value(changedValue(propertyId, newValue, node)),
                    tree(), nodeId, true, hresult);
        }
        UiaWindow.say("property " + propertyId + " changed -> 0x"
                    + Integer.toHexString(hresult));
    }

    /**
     * The property a change raises, or {@code 0} for one this platform is not told about.
     *
     * @param event what changed
     * @param node  the node it changed on, or {@code null} when it is no longer in the tree
     */
    static int changedProperty(AccessibleEvent event, AccessibleNode node) {
        return switch (event.type()) {
            case NAME_CHANGED -> UiaIds.NAME;
            case DESCRIPTION_CHANGED -> UiaIds.HELP_TEXT;
            // VALUE_CHANGED raises up to two properties and never comes here (raiseValue).
            case STATE_CHANGED -> switch (event.state()) {
                case CHECKED, MIXED -> UiaIds.TOGGLE_STATE;
                case ENABLED -> UiaIds.IS_ENABLED;
                case SELECTED -> UiaIds.SELECTION_ITEM_IS_SELECTED;
                case EXPANDED -> UiaIds.EXPAND_COLLAPSE_EXPAND_COLLAPSE_STATE;
                case READ_ONLY -> UiaIds.VALUE_IS_READ_ONLY;
                // The status string UiaProperties answers BUSY with; a client that caches it is
                // told when the item starts and stops working, or it would go on reading a folder
                // as loading after its children arrived.
                case BUSY -> UiaIds.ITEM_STATUS;
                // A field's two states, which a client that read either on focus would otherwise go
                // on holding after the form changed them: a field left required, an error fixed.
                case REQUIRED -> UiaIds.IS_REQUIRED_FOR_FORM;
                case INVALID -> UiaIds.IS_DATA_VALID_FOR_FORM;
                default -> 0;
            };
            // A rectangle that moved is not raised (raise() says why, before it gets here).
            default -> 0;
        };
    }

    /**
     * The <b>second</b> property one change moves, or {@code 0} for a change that moves one.
     *
     * <p>There is exactly one today, settled 2026-09-16: a sorted column header's direction is
     * carried on this platform by {@code ItemStatus} <b>and</b> {@code HelpText}, File Explorer's
     * convention, and both are answered from the node's description ({@code UiaProperties}). So the
     * description that moves when a column is re-sorted moves both, and a client that caches
     * {@code ItemStatus} — the property the convention exists for — went on saying the old
     * direction, because a sort reaches this bridge as a description change and
     * {@code DESCRIPTION_CHANGED} raised {@code HelpText} alone. The integration log recorded the
     * gap as "a sort arrives as a publish, not a state change", which is half right: it is not a
     * state change, and it is not silent either.
     *
     * <p><b>The guard is the header row and not the direction</b>, and it is deliberately wider
     * than the getter's {@code isSortedHeader}, which also asks for a direction that is not
     * {@code NONE}: the change that <em>ends</em> a sort leaves the facet at {@code NONE} and the
     * description empty, and that is precisely the moment a cached status is most wrong, so a
     * guard that asked the facet would go silent exactly there.
     *
     * <p><b>What a client reads in the gap between the two guards</b> is nothing, in both senses:
     * the values this raises are the ones {@link UiaProperties#valueOf} answers, because they go
     * through {@link #changedValue} (2026-09-16), so a header cell whose description is its own and
     * whose column is not sorted — the first widget to write anything but a sort phrase there;
     * {@code Table} writes only that — raises a change from nothing to nothing rather than
     * announcing a status the element denies. The cost of the wider guard is that no-op change; the
     * cost of the narrower one would be a stale direction that outlives the sort, and a client that
     * re-reads finds the getter and the event saying the same thing either way.
     *
     * <p><b>And not while BUSY holds</b>, which is the same choice recorded beside the getter: busy
     * owns the one string while it lasts, so the description moving underneath it does not move
     * what a client reads. What busy leaves behind is the sort phrase again, and the
     * {@code BUSY} change that clears it carries exactly that ({@link #changedValue}).
     *
     * @param event what changed
     * @param node  the node it changed on, or {@code null} when it is no longer in the tree
     */
    static int alsoChangedProperty(AccessibleEvent event, AccessibleNode node) {
        if (event.type() != AccessibleEvent.Type.DESCRIPTION_CHANGED || node == null
                || node.cell() == null || node.cell().row() != -1 // ADR 041 §7's header row
                || node.has(Accessible.State.BUSY)) {
            return 0;
        }
        return UiaIds.ITEM_STATUS;
    }

    /**
     * A change's value as the property carries it, where that is not the model's own type.
     *
     * <p>{@code ItemStatus} is the whole of it, because it is the one property here answered from
     * two model facts at once: {@code BUSY}, which moves as a boolean, and a sorted column header's
     * direction, which moves as a description. <b>What is raised is what
     * {@link UiaProperties#valueOf} would answer</b> — that is the rule, and it is not decoration:
     * a client caches the value a property change carries and re-reads the property when it does
     * not, so an event and a getter that disagree leave it holding a status the element denies.
     *
     * <ul>
     *   <li><b>Busy true</b> is the busy word, in the node's own language, which is what the getter
     *       answers while the state holds.</li>
     *   <li><b>Busy false</b> is whatever the node carries when it is not busy
     *       ({@link UiaProperties#statusWhenNotBusy}): nothing for an ordinary item, and the sort
     *       phrase for a header that is both busy and sorted — where until 2026-09-16 this returned
     *       the empty string, so the moment busy cleared on a sorted header the client was told the
     *       status was "" while {@code GetPropertyValue} answered "Sorted ascending". It is the
     *       not-busy answer on both sides of the change: the node in the published tree carries
     *       {@code BUSY} on the busy side, so asking the getter for the old value of a busy that has
     *       just been set would answer the busy word twice.</li>
     *   <li><b>A description</b> is the status only where the getter reads it as one, which is a
     *       sorted header's ({@link UiaProperties#statusOf}); on any other header cell the change
     *       carries nothing, which is what the element answers there.</li>
     * </ul>
     *
     * <p>Nothing is the absence of a value and not an empty string: {@code null} is written as
     * {@code VT_EMPTY}, which is exactly what the getter's {@code null} is written as.
     *
     * @param propertyId the property {@link #changedProperty} chose
     * @param value      the event's old or new value
     * @param node       the node, for its locale and its facets, or {@code null} when it is gone
     */
    static Object changedValue(int propertyId, Object value, AccessibleNode node) {
        if (propertyId == UiaIds.IS_DATA_VALID_FOR_FORM && value instanceof Boolean invalid) {
            // The model moves INVALID and the property is its inverse, as the getter answers it.
            return !invalid;
        }
        if (propertyId != UiaIds.ITEM_STATUS) {
            return value;
        }
        if (value instanceof Boolean busy) {
            return busy ? StateNames.of(Accessible.State.BUSY,
                    node != null ? node.locale() : java.util.Locale.ENGLISH)
                    : UiaProperties.statusWhenNotBusy(node);
        }
        if (value instanceof String description) {
            return UiaProperties.statusOf(node, description);
        }
        return value;
    }

    /**
     * Writes a value into a variant <b>as the property's own type</b>, which is not always the
     * model's.
     *
     * <p>The toolkit says a check box is checked with a boolean, and UI Automation says it with an
     * integer: {@code ToggleState} is an enumeration, and so is {@code ExpandCollapseState}. A
     * boolean written where a client expects one of those is not a wrong value, it is a wrong
     * <em>type</em> — and a client reading it hears nothing rather than hearing the opposite, which
     * is why the first live run of this path announced the focus move and stayed silent about the
     * state that moved with it.
     */
    private void write(java.nio.ByteBuffer variant, int propertyId, Object value) {
        boolean anEnumeration = propertyId == UiaIds.TOGGLE_STATE
                || propertyId == UiaIds.EXPAND_COLLAPSE_EXPAND_COLLAPSE_STATE;
        if (value instanceof Boolean flag && anEnumeration) {
            UiaVariant.i4(variant, 0, flag ? 1 : 0);
        } else if (value instanceof Boolean flag) {
            UiaVariant.bool(variant, 0, flag);
        } else if (value instanceof Number number) {
            UiaVariant.r8(variant, 0, number.doubleValue());
        } else if (value instanceof String text) {
            UiaVariant.bstr(variant, 0, UiaStrings.system().allocate(text));
        } else {
            UiaVariant.empty(variant, 0);
        }
    }

    private void freeIfString(java.nio.ByteBuffer variant) {
        if (UiaVariant.tagOf(variant, 0) == UiaVariant.VT_BSTR) {
            UiaStrings.free(variant.getLong(UiaVariant.PAYLOAD));
        }
    }

    @Override
    protected void releasePlatformHalf() {
        closed = true;
        // The root provider was disconnected by the registry empty that ran before this, which is
        // the only order that works: see disconnectRootProvider. What is left is the window.
        UiaWindow window = attachedWindow;
        if (window != null) {
            window.detach();
            attachedWindow = null;
        }
    }

    /**
     * Tells UI Automation to drop the root provider, <b>while the object behind it is still
     * alive.</b>
     *
     * <p>{@code UiaDisconnectProvider} is not a note to a table: it releases every reference the
     * platform holds on the provider, and a release is a call through the object's own vtable —
     * {@code Release} is one of the closures this bridge made. Freeing the registry first and
     * disconnecting after therefore hands the platform a pointer whose closures are gone, and the
     * call lands in freed trampoline memory: an access violation in the message pump on every
     * window close, which is how every live run on the guest ended once a client had asked for
     * the root, benchmark included. The base class empties the registry before it releases the
     * platform half, so the disconnect belongs at the top of the empty and not in the release.
     *
     * <p>Our own root provider, and not the window's: the host provider is UI Automation's own
     * and every reference to it was handed over already.
     */
    private String disconnectRootProvider() {
        long provider = rootProviderForDisconnect;
        if (provider == 0) {
            return null;
        }
        rootProviderForDisconnect = 0;
        // Whether the registry still holds the object behind the pointer, read before the
        // call: the trace says so, and the test that pins this order reads the trace.
        boolean alive = objects.containsKey(provider);
        Uia.disconnectProvider(provider);
        return "0x" + Long.toHexString(provider) + " alive=" + alive;
    }

    /**
     * Says that {@code UiaDisconnectProvider} was called, in both vocabularies: the {@code CALL}
     * line every {@code UIAutomationCore} entry point writes, and the note this bridge has always
     * written here.
     *
     * <p>Said by the caller, once the guard is released: the empty holds {@code vendGuard} on the
     * user-interface thread and a line is a flushed write to a file when a guest run named one.
     *
     * @param what the pointer and whether the registry still held it, or {@code null} when there
     *             was nothing to disconnect
     */
    private static void sayDisconnected(String what) {
        if (what == null) {
            return;
        }
        if (UiaTrace.on()) {
            UiaTrace.line("CALL", "UiaDisconnectProvider provider=" + what);
        }
        UiaWindow.say("disconnected root provider " + what);
    }

    /**
     * The whole-registry empty.
     *
     * <p><b>By identity, because one object answers to several pointers.</b> An element serving the
     * two interfaces every node has, plus one per pattern it vends, appears in the pointer map
     * three or four times — and freeing it once per pointer frees closures that are already gone.
     * That is a crash in this process rather than a leak, which is the better failure to have found
     * here.
     */
    /**
     * <p>Over a live host, the registry is emptied: the elements it holds stand for a tree that is
     * about to be replaced, and an element that outlived its host would answer about a node from
     * someone else's window.
     */
    @Override
    protected void invalidateEverythingVended() {
        // The drain thread first, stopped and joined: it is the only other remover, and a raise
        // in flight holds an element this is about to free (§3.4).
        stopDrain();
        java.util.Set<UiaObject> distinct =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        // And any other window's drain thread raising on one of these elements, or RPC thread
        // handing one over, finishes first (raiseOnElement, handOverFromAnotherWindow).
        String disconnected;
        int others;
        int freedNow = 0;
        int kept = 0;
        // Whatever an earlier teardown left for the platform to release has been released by now
        // is freed first, on this thread, where none of its closures can be running.
        freeTheRetired();
        synchronized (vendGuard) {
            // While it holds the guard: a WM_GETOBJECT the pumping calls below let in, and a
            // hand-over UI Automation makes for one from an answer thread, read this.
            emptying = true;
            try {
                // First, the window's own registration: UI Automation caches the provider a window
                // answered WM_GETOBJECT with, keyed by the HWND, and the documented teardown is to
                // hand it NULL for that window before the provider goes (what a WM_DESTROY handler
                // does; here the scene detaches while the window is still alive, and UiaWindow does
                // the same on WM_DESTROY for a window that dies under an attached bridge). Without
                // it the cache kept a pointer to the root, and the popup's close crashed the process
                // in a freed trampoline some 240 ms after the objects below were freed, with every
                // object disconnected (readings/p5w3-windows/date-picker-native-fix-1).
                //
                // Only for a window that answered with a provider: there is nothing in the cache
                // otherwise, and the call is not free. UiaReturnRawElementProvider pumps the thread's
                // sent messages, so at the first bind -- where this runs before the scene has
                // published the window's node -- every WM_GETOBJECT a reader had sent since the
                // window appeared was dispatched from inside this call and answered "no provider".
                // Measured 2026-09-23 with the Java stack of each such answer in the trace, in every
                // run of every script; NVDA then read the window by MSAA and never subscribed to
                // focus in 3 runs of 4 (readings of 2026-09-23, list-multi-windows).
                if (rootProviderForDisconnect != 0) {
                    withdrawTheWindowsProvider();
                }
                // Then, while every closure the platform may call back through is still there.
                long root = rootProviderForDisconnect;
                disconnected = disconnectRootProvider();
                distinct.addAll(objects.values());
                others = disconnectEveryOther(distinct, root);
                objects.clear();
                elements.empty();
                // Then each object is let go of, and freed now only if the platform holds no reference
                // on it any more: the disconnects above release UI Automation's own, a client's proxies
                // release theirs on their own threads afterwards, and an object freed under one of
                // those is a crash (UiaObject#retire).
                for (UiaObject object : distinct) {
                    boolean isRoot = root != 0 && object.pointers().contains(root);
                    if (object.retire()) {
                        freedNow++;
                    } else {
                        kept++;
                        UiaWindow.say("kept " + (isRoot ? "the root" : "an element") + " with "
                                + object.references() + " references left; the root was handed over "
                                + rootsHandedOver + " times");
                    }
                }
                ANNOUNCED.updateAndGet(last -> last != null && last.owner() == this ? null : last);
            } finally {
                emptying = false;
            }
        }
        sayDisconnected(disconnected);
        sayDisconnectedOthers(others);
        UiaWindow.say("freed " + freedNow + " objects" + (kept == 0 ? ""
                : ", kept " + kept + " the platform still references, to be freed when it lets go"));
    }

    /**
     * Every other element a client was handed, disconnected the same way and for the same reason
     * as the root, before its closures go (read on the Windows guest 2026-09-22).
     *
     * <p>Until then the root was the one provider disconnected here, on the reading that it is the
     * one {@code UiaReturnRawElementProvider} handed over. Every other element a client had reached
     * — through {@code Navigate}, {@code GetFocus}, a pattern's {@code GetPatternProvider} — was
     * handed over with a reference of its own and then freed here with whatever references UI
     * Automation still held on it, and a release through one of those after the free is the same
     * call into freed trampoline memory the root's order avoids. With NVDA attached, closing a date
     * picker's native popup freed fourteen objects of which one was disconnected, and the process
     * died in {@code jvm.dll} with an access violation about 30 ms later, every time
     * ({@code readings/p5w3-windows/date-picker-native-1}: {@code freed 14 objects}, then a Windows
     * Application Error 1000, {@code 0xc0000005}; the 2026-09-16 runs of the same script hung
     * instead, on the order this bridge had then). {@code UiaDisconnectProvider} takes any
     * {@code IRawElementProviderSimple}, so each object is disconnected through the simple
     * interface every one of them serves: one call per element a client was ever handed, on the
     * user-interface thread, under the guard, while the closures it calls back through are alive. A
     * window nobody read holds no element and pays nothing here.
     *
     * @param distinct every object of the registry, by identity
     * @param root     the root's pointer, disconnected already, or {@code 0}
     * @return how many were disconnected here
     */
    private static int disconnectEveryOther(java.util.Set<UiaObject> distinct, long root) {
        int count = 0;
        for (UiaObject object : distinct) {
            long simple = object.pointerFor(UiaInterfaces.RAW_ELEMENT_PROVIDER_SIMPLE);
            if (simple == 0 || simple == root) {
                continue;
            }
            Uia.disconnectProvider(simple);
            count++;
        }
        return count;
    }

    /**
     * Tells UI Automation this window answers with no provider any more:
     * {@code UiaReturnRawElementProvider(hwnd, 0, 0, NULL)}, the call the platform documents for
     * {@code WM_DESTROY}. Under the guard, before the root is disconnected; a no-op on a machine
     * without the platform, and harmless for a window that was never asked.
     */
    private void withdrawTheWindowsProvider() {
        if (hwnd == 0) {
            return;
        }
        Uia.returnRawElementProvider(hwnd, 0, 0, 0);
        UiaWindow.say("withdrew the window's provider");
    }

    /**
     * Frees the objects a teardown kept for the platform whose last reference has since been
     * released ({@link UiaObject#freeRetired}): once per frame of any window, and before any
     * teardown, on the user-interface thread.
     */
    private static void freeTheRetired() {
        int freed = UiaObject.freeRetired();
        if (freed > 0) {
            UiaWindow.say("freed " + freed + " retired objects the platform had let go of");
        }
    }

    /** Says how many providers besides the root were disconnected, once the guard is released. */
    private static void sayDisconnectedOthers(int count) {
        if (count == 0) {
            return;
        }
        if (UiaTrace.on()) {
            UiaTrace.line("CALL", "UiaDisconnectProvider on " + count
                    + " more providers, each before its closures are freed");
        }
        UiaWindow.say("disconnected " + count + " more providers");
    }

    /**
     * What a window procedure answers {@code WM_GETOBJECT} with.
     *
     * <p>The one place UI Automation is told this window has a provider at all. It is answered
     * synchronously, on the user-interface thread, inside the message — so the tree it hands over
     * is the one already tree(), and nothing walks here.
     *
     * @param wparam the message's own
     * @param lparam the same
     * @return the {@code LRESULT} for the window procedure to return
     */
    public long answerGetObject(long wparam, long lparam) {
        noteAsked();
        // And NOTHING is published or requested here. §3.1 first said to publish inside this
        // message, before the root is handed over; measured with NVDA on 2026-09-07, a publish
        // inside the ask — and, in a second run, one merely requested for the next frame — left
        // the reader announcing the window and never anything in it, while the same build that
        // handed over the tree it already had and let the gate do the rest read every value. The
        // priming publish is a truthful tree; the ask opens the gate (noteAsked), and the first
        // frame something moves publishes and raises it, outside anyone's call.
        //
        // 2026-09-16: that measurement's two runs are no longer evidence for anything, and what
        // this answers when it has nothing was the defect. Ten runs of one build with the trace on
        // split four spoken and six silent, and the line that decided every one of them is this
        // one: a run whose two asks both fell before the first publish answered 0 twice, and
        // AdviseEventAdded(AUTOMATION_FOCUS_CHANGED) then never arrived, so every focus event of
        // that run was raised S_OK into a subscription nobody had made — which is exactly
        // "announcing the window and never anything in it", the symptom the 2026-09-07 note read as
        // the cost of publishing inside the ask. It was the cost of answering nothing. The rule
        // above stands unchanged — nothing is published from inside this message — and the tree
        // that makes it answerable now exists before the message can arrive: the scene publishes
        // the window's own node at the bind (AccessibilityBridge#needsRootBeforeTheFirstFrame).
        // Ten runs, four with the reader started after the first publish, are in
        // readings/phase5-windows-diagnosis/evidence-table.txt.
        if (emptying) {
            // Inside this bridge's own empty, let in by its withdraw or a disconnect: the root it
            // would hand over is the provider being disconnected, and the platform's rule for
            // UiaDisconnectProvider is not to hand that one to a re-entrant WM_GETOBJECT, or it
            // may not be fully disconnected -- a root UI Automation still holds after its closures
            // are freed is the crash the empty's withdraw exists for. It is also the one moment this
            // thread holds the guard a hand-over from the answer thread could wait on
            // (UiaAnswerThread). So the window answers as it does with no bridge. A detach changes
            // nothing by it: the tree is dropped before its empty, and an ask there found no root
            // already. Only a rebind over a live window empties with a tree still published, and
            // the ask has to land inside its withdraw or its disconnects.
            UiaWindow.say("asked for the root inside the window's own empty: answered no provider");
            return 0;
        }
        AccessibleTree tree = tree();
        boolean held = UiaTrace.on() && tree.nodeCount() > 0 && holdsElementFor(tree.root().id());
        long root = rootElement();
        long answer = root == 0 ? 0 : Uia.returnRawElementProvider(hwnd, wparam, lparam, root);
        if (root != 0) {
            rootsHandedOver++;
        }
        if (UiaTrace.on()) {
            UiaTrace.line("CALL", "UiaReturnRawElementProvider hwnd=0x" + Long.toHexString(hwnd)
                    + " wparam=0x" + Long.toHexString(wparam)
                    + " lparam=" + (int) lparam
                    + ' ' + (tree.nodeCount() == 0 ? "root=none" : UiaTrace.element(tree,
                            tree.root().id()))
                    + " element=" + (held ? "held" : "minted")
                    + " provider=0x" + Long.toHexString(root)
                    + " lresult=" + answer);
        }
        return answer;
    }

    /**
     * A client asked this window for something — any {@code WM_GETOBJECT}, whichever object it
     * named. For the next {@link #ASKED_WINDOW_NANOS} this window is read, even by a client that
     * never subscribes to anything. User-interface thread, inside the message.
     */
    public void noteAsked() {
        lastAskedNanos = clock.getAsLong();
        owedAnEvent = true;
    }

    /**
     * A client read or asked something of an element it already holds. Such a call arrives with
     * no {@code WM_GETOBJECT}: a client that found a control once and keeps its element, as a
     * tool that drives the application does while it waits for a button to enable, never asks for
     * the root again. With only the root's asks counted, the gate shut two seconds after the
     * element was found and every later read was answered from the tree of that moment: a table
     * scrolled through its own pattern reported the percent it had before, and a property polled
     * for a change never changed. Any call an element answers counts as an ask now, and the one
     * that finds the gate shut asks for a fresh tree, which the call after it reads. Any thread.
     */
    void noteRead() {
        long now = clock.getAsLong();
        boolean lapsed = now - lastAskedNanos >= ASKED_WINDOW_NANOS;
        lastAskedNanos = now;
        if (lapsed && advised.get() == 0) {
            Host current = host();
            if (current != null) {
                current.requestRepublish();
            }
        }
    }

    /** @return whether a client asked and has not yet heard a change; for tests. */
    boolean owesAnEvent() {
        return owedAnEvent;
    }

    /**
     * How many times this window's root was handed to the system in answer to its ask, for the
     * line a close writes of a root it could not free. Each hand-over is counted for the system,
     * and whether the system gives every one back was measured under a reader and not settled:
     * with the count given back here as soon as the call returned, a close still found sixteen
     * or seventeen references on the root, the reader's own, against twenty-two and thirty-four
     * without, over some twenty hand-overs each (2026-10-13).
     */
    private int rootsHandedOver;

    /** @return the root node's element, minting it if this is the first ask, or {@code 0} */
    private long rootElement() {
        AccessibleTree tree = tree();
        // The simple interface, because that is what UiaReturnRawElementProvider is declared to
        // take -- and referenced, because UI Automation keeps it.
        if (tree.nodeCount() == 0) {
            return 0;
        }
        long provider = handOver(tree.root().id(), UiaInterfaces.RAW_ELEMENT_PROVIDER_SIMPLE);
        rootProviderForDisconnect = provider;
        return provider;
    }

    /**
     * Everything the slots read, in one place, so that no element holds anything but its own
     * identifier.
     */
    private final UiaProvider.Context context = new UiaProvider.Context() {

        @Override
        public AccessibleTree tree() {
            noteRead();
            return UiaBridge.this.tree();
        }

        @Override
        public long patternProviderFor(long nodeId, int patternId) {
            return handOver(nodeId, UiaPatternProviders.interfaceFor(patternId));
        }

        /**
         * <p>Asked for afresh every time, and never cached.
         *
         * <p>{@code UiaHostProviderFromHwnd} answers with a reference the caller owns, and the
         * caller here is UI Automation, which releases it when it is done. Handing the same
         * pointer over twice hands over a reference we no longer have — the second client to ask
         * gets an object that has already been freed. That is not a subtle failure and it is not a
         * slow one: the live run crashed on the second {@code WM_GETOBJECT}, in native code, with
         * no Java frame to name.
         */
        @Override
        public long hostProvider() {
            long provider = Uia.hostProviderFromHwnd(hwnd);
            if (UiaTrace.on()) {
                UiaTrace.line("CALL", "UiaHostProviderFromHwnd hwnd=0x" + Long.toHexString(hwnd)
                        + " provider=0x" + Long.toHexString(provider));
            }
            return provider;
        }

        @Override
        public UiaStrings.Allocator strings() {
            return UiaStrings.system();
        }

        @Override
        public long int32Array(int[] values) {
            return UiaStrings.int32Array(values);
        }

        @Override
        public long unknownArray(long[] pointers) {
            return UiaStrings.unknownArray(pointers);
        }

        /**
         * <p><b>The fragment interface and not the object's primary one.</b> Every pointer a COM
         * method returns has a declared type, and a client walking slot 5 of what it believes is
         * {@code IRawElementProviderFragment} finds slot 5 of whatever vtable it was actually
         * handed. Answering navigation with the simple interface is the same misdispatch the slot
         * order was read to prevent, arriving through the other door -- and it is what the live run
         * caught: every call answered S_OK and UI Automation refused the provider anyway.
         */
        @Override
        public long elementFor(long nodeId) {
            return handOver(nodeId, UiaInterfaces.RAW_ELEMENT_PROVIDER_FRAGMENT);
        }

        @Override
        public long simpleElementFor(long nodeId) {
            return handOver(nodeId, UiaInterfaces.RAW_ELEMENT_PROVIDER_SIMPLE);
        }

        /** <p>And the fragment <em>root</em> interface here, for the same reason. */
        @Override
        public long rootElement() {
            AccessibleTree tree = tree();
            return tree.nodeCount() == 0 ? 0
                    : handOver(tree.root().id(), UiaInterfaces.RAW_ELEMENT_PROVIDER_FRAGMENT_ROOT);
        }

        @Override
        public boolean requestFocus(long nodeId) {
            return perform(nodeId, Accessible.Action.FOCUS, Accessible.Argument.NONE);
        }

        @Override
        public boolean hasKeyboardFocus(long nodeId) {
            return UiaBridge.this.hasKeyboardFocus(nodeId);
        }

        /**
         * <p>The popup window's own fragment pointer, handed over by the bridge that holds it,
         * under that bridge's guard, and referenced there: the element UI Automation raised the
         * focus change on.
         */
        @Override
        public long elementInAnotherWindowFor(long nodeId) {
            UiaBridge holder = openBridgeHolding(nodeId);
            return holder == null ? 0 : holder.handOverFromAnotherWindow(nodeId,
                    UiaInterfaces.RAW_ELEMENT_PROVIDER_FRAGMENT);
        }

        /**
         * <p>The same hand-over, through the simple interface the relation properties declare:
         * a {@code ControllerFor}, {@code LabeledBy} or {@code DescribedBy} target that
         * another open window holds is that window's element, minted and referenced there, under
         * that bridge's guard.
         */
        @Override
        public long simpleElementInAnotherWindowFor(long nodeId) {
            UiaBridge holder = openBridgeHolding(nodeId);
            return holder == null ? 0 : holder.handOverFromAnotherWindow(nodeId,
                    UiaInterfaces.RAW_ELEMENT_PROVIDER_SIMPLE);
        }

        @Override
        public long cursorFromAnotherWindow() {
            return UiaBridge.this.cursorFromAnotherWindow();
        }

        @Override
        public void eventAdvised(int eventId, int[] propertyIds, boolean added) {
            int now = added ? advised.incrementAndGet() : advised.decrementAndGet();
            UiaWindow.say("advise " + (added ? "added" : "removed") + " event " + eventId
                        + " properties " + java.util.Arrays.toString(propertyIds)
                        + " standing=" + now + " on " + Thread.currentThread().getName());
        }

        @Override
        public boolean perform(long nodeId, Accessible.Action action, Accessible.Argument arg) {
            Host current = host();
            return current != null && current.perform(nodeId, action, arg);
        }
    };

    /**
     * One interface pointer of a node's element, counted for the caller.
     *
     * <p>Every pointer this bridge returns from a COM method is a reference the caller owns and
     * will release, so it is counted here. Handing one over uncounted is an object freed while a
     * client still holds it.
     *
     * @param nodeId the node
     * @param iface  which of its interfaces, or {@code null} for none
     * @return the pointer, already referenced, or {@code 0}
     */
    private long handOver(long nodeId, UiaInterfaces.Vtable iface) {
        if (iface == null) {
            return 0;
        }
        UiaElement element = elementOf(nodeId);
        if (element == null) {
            return 0;
        }
        UiaObject object = objects.get(element.pointer());
        // Looked up, served and counted under the object's own lock, which retiring it takes:
        // the node can leave between the lookup and the count, and a retired object answers 0.
        return object == null ? 0 : object.handOut(iface);
    }

    /**
     * The element for a node, made once however many RPC threads ask at once.
     *
     * <p>An element serves the two interfaces every node has, the fragment root's two where it is
     * the root, and one interface per pattern the node vends — all on one object, so a client that
     * queried for the toggle interface and one that queried for the fragment interface are holding
     * the same thing and can tell.
     *
     * <p><b>The pattern interfaces are the node's set as the snapshot has it at each ask, not at
     * the first one (2026-09-15).</b> They are the object's {@linkplain UiaObject.Varying
     * varying} interfaces: every query and every hand-over reads {@link UiaPatterns#supports}
     * against the tree of that moment, builds a pattern gained since in a field the object
     * reserved, and refuses one lost since. Before, the list was fixed when the element was
     * minted, so a Tree element minted before its cursor row existed answered {@code Invoke} with
     * a null for as long as the client held it, and a calendar cell first seen in the month
     * chooser never regained {@code SelectionItem} in the day view. <b>Nothing is re-minted</b>:
     * the registry entry, the identity pointer, the reference count and every pointer a client
     * holds stay what they were, the root's included, so {@link #disconnectRootProvider} still
     * disconnects the one root UI Automation was handed.
     *
     * @param nodeId a node from the tree() tree
     * @return its element, or {@code null} when the tree no longer holds that node
     */
    private UiaElement elementOf(long nodeId) {
        AccessibleTree tree = tree();
        int index = tree.indexOf(nodeId);
        if (index < 0) {
            return null;
        }
        boolean isRoot = tree.root().id() == nodeId;
        return elements.forNode(nodeId, id -> {
            List<UiaObject.Served> served = new ArrayList<>();
            served.add(new UiaObject.Served(UiaInterfaces.RAW_ELEMENT_PROVIDER_SIMPLE,
                    UiaProvider.simpleSlots(id, context)));
            served.add(new UiaObject.Served(UiaInterfaces.RAW_ELEMENT_PROVIDER_FRAGMENT,
                    UiaProvider.fragmentSlots(id, context)));
            if (isRoot) {
                served.add(new UiaObject.Served(UiaInterfaces.RAW_ELEMENT_PROVIDER_FRAGMENT_ROOT,
                        UiaProvider.fragmentRootSlots(context)));
                // The root alone, because it is where UI Automation looks for it: a client's
                // subscription covers a window, and the window is what the root stands for.
                served.add(new UiaObject.Served(UiaInterfaces.ADVISE_EVENTS,
                        UiaProvider.adviseEventsSlots(context)));
            }
            UiaObject object = UiaObject.create(served, new PatternsOf(id), () -> { });
            object.pointers().forEach(pointer -> objects.put(pointer, object));
            return new Element(object, objects);
        });
    }

    /**
     * One node's pattern interfaces as the snapshot of the moment decides them: what an element's
     * object asks on every query and hand-over. Holds the node's identifier and nothing else.
     */
    private final class PatternsOf implements UiaObject.Varying {

        private final long nodeId;

        /**
         * The node as the last snapshot asked about has it, so that the thirteen candidates a mint
         * asks, and every later query against the same snapshot, find the node once rather than
         * once per candidate: {@link AccessibleTree#find} is linear in the tree. Replaced whole
         * when the snapshot is a different one; any RPC thread may write it, and a lost write
         * costs one more search.
         */
        private volatile Resolved resolved;

        PatternsOf(long nodeId) {
            this.nodeId = nodeId;
        }

        @Override
        public List<UiaInterfaces.Vtable> candidates() {
            return PATTERN_INTERFACES;
        }

        @Override
        public boolean servesNow(UiaInterfaces.Vtable iface) {
            AccessibleTree tree = tree();
            Resolved last = resolved;
            if (last == null || last.tree() != tree) {
                last = new Resolved(tree, tree.find(nodeId));
                resolved = last;
            }
            return last.node() != null && UiaPatterns.supports(tree, last.node(), patternOf(iface));
        }

        @Override
        public Map<String, ? extends org.lwjgl.system.CallbackI> slotsFor(
                UiaInterfaces.Vtable iface) {
            return UiaPatternProviders.slotsFor(patternOf(iface), nodeId, context);
        }
    }

    /** One node found in one snapshot, or not found there ({@code node} null). */
    private record Resolved(AccessibleTree tree, AccessibleNode node) {
    }

    /** The patterns a node may vend, asked in a fixed order so an element is built the same way. */
    private static final int[] PATTERNS = {
            UiaIds.INVOKE_PATTERN, UiaIds.TOGGLE_PATTERN, UiaIds.VALUE_PATTERN,
            UiaIds.RANGE_VALUE_PATTERN, UiaIds.EXPAND_COLLAPSE_PATTERN,
            UiaIds.SELECTION_PATTERN, UiaIds.SELECTION_ITEM_PATTERN, UiaIds.SCROLL_PATTERN,
            UiaIds.SCROLL_ITEM_PATTERN,
            UiaIds.GRID_PATTERN, UiaIds.TABLE_PATTERN, UiaIds.GRID_ITEM_PATTERN,
            UiaIds.TABLE_ITEM_PATTERN,
    };

    /** The interface each of {@link #PATTERNS} is served through, in the same order. */
    private static final List<UiaInterfaces.Vtable> PATTERN_INTERFACES =
            java.util.Arrays.stream(PATTERNS).mapToObj(UiaPatternProviders::interfaceFor).toList();

    /** @return the pattern an interface of {@link #PATTERN_INTERFACES} serves */
    private static int patternOf(UiaInterfaces.Vtable iface) {
        // By identity: the tables are constants, and a record's equals compares the slot lists.
        for (int i = 0; i < PATTERNS.length; i++) {
            if (PATTERN_INTERFACES.get(i) == iface) {
                return PATTERNS[i];
            }
        }
        throw new IllegalArgumentException(iface.name() + " serves no pattern of this bridge");
    }

    /** One node's COM object, as the registry sees it. */
    private record Element(UiaObject object, Map<Long, UiaObject> objects) implements UiaElement {

        @Override
        public long pointer() {
            return object.pointer();
        }

        @Override
        public void release() {
            // Removal is not release of what a client holds: the object answers "not available"
            // until every client reference drops. But the registry's own claim ends here, node by
            // node. Left to the whole-registry empty, the object of every node a client had
            // reached and that later left the tree stayed until its window closed, which for an
            // application's main window is never.
            if (objects.remove(object.pointer()) == null) {
                return; // the whole registry is being emptied, and that retires every object itself
            }
            object.pointers().forEach(objects::remove);
            object.retireLater();
        }
    }
}
