package limn.demo.a11y;

import limn.components.SelectionMode;

import limn.backend.Backend;
import limn.backend.NativeWindow;
import limn.backend.WindowConfig;
import limn.backend.lwjgl.LwjglBackend;
import limn.accessibility.Accessible;
import limn.accessibility.Accessible.Role;
import limn.components.Avatar;
import limn.components.AvatarGroup;
import limn.components.Badge;
import limn.components.Button;
import limn.components.ButtonGroup;
import limn.components.Checkbox;
import limn.components.ColorPicker;
import limn.components.ColorPickerButton;
import limn.components.ComboBox;
import limn.components.ContextMenus;
import limn.components.Dialog;
import limn.components.DisplayMode;
import limn.components.Field;
import limn.components.ImageView;
import limn.components.Label;
import limn.components.ListView;
import limn.components.MediaControls;
import limn.components.Menu;
import limn.components.MenuBar;
import limn.components.MenuItem;
import limn.components.PasswordField;
import limn.components.Popover;
import limn.components.PopupMenu;
import limn.components.Tone;
import limn.components.ProgressBar;
import limn.components.RadioButton;
import limn.components.ScrollBar;
import limn.components.ScrollView;
import limn.components.SearchField;
import limn.components.SegmentedControl;
import limn.components.Separator;
import limn.components.RangeSlider;
import limn.components.Card;
import limn.components.Expander;
import limn.components.ExpanderGroup;
import limn.components.Slider;
import limn.components.Spinner;
import limn.components.SplitPane;
import limn.components.TabbedPane;
import limn.components.date.CalendarView;
import limn.components.date.DateField;
import limn.components.date.DatePicker;
import limn.components.date.DayMark;
import limn.components.table.Table;
import limn.components.TextArea;
import limn.components.TextField;
import limn.components.Validation;
import limn.components.Theme;
import limn.components.SelectionBar;
import limn.components.ToolBar;
import limn.components.Breadcrumbs;
import limn.components.VideoView;
import limn.components.Viewport3D;
import limn.components.chart.BarChart;
import limn.components.chart.ChartSeries;
import limn.components.chart.DonutChart;
import limn.components.chart.LineChart;
import limn.concurrent.Ui;
import limn.graphics.Canvas;
import limn.graphics.Color;
import limn.graphics.Icon;
import limn.graphics.Image;
import limn.i18n.I18nString;
import limn.scene.Constraints;
import limn.scene.Insets;
import limn.scene.Scene;
import limn.scene.Size;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.Expanded;
import limn.scene.layout.Flex;
import limn.scene.layout.Padding;
import limn.scene.layout.Row;
import limn.scene.layout.SizedBox;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import static limn.testing.SceneDriver.drive;

/**
 * Every component with an accessibility surface, each in a small scene built the way a screen
 * reader user would find <em>correct</em>: every focusable control named the way the toolkit
 * intends — a caption bound with {@link Label#setLabelFor}, an application name on a picture, a
 * tooltip on an icon-only button, a title on a dialog — and nothing copied from the showcase
 * sink, which is a showcase of what the widgets look like and not of what they say.
 *
 * <p>It is a reference in two directions. {@code AccessibleGalleryTest} in this module's tests
 * renders every entry headlessly in both palettes and asserts the four invariants of
 * {@code AccessibleInvariants} over the published trees, and asserts that every toolkit class
 * overriding an accessibility hook has an entry here — so a component cannot gain an accessible
 * surface without a scene that shows it used right. And {@link #main} opens the same entries in a
 * real window with a picker, so a reader on a guest can be pointed at exactly the scene the test
 * read.
 *
 * <p>An entry names the classes it <b>covers</b>: the components whose hooks the scene exercises.
 * That list is what the completeness test matches against the toolkit's sources, and it holds
 * only classes that declare a hook — {@code ButtonGroup}, {@code Menu} and {@code MenuItem} are
 * models with no node of their own and are not listed, though the scenes use them.
 *
 * <p>The entries a screen reader is run over carry a {@link ReaderScript}: what a person presses,
 * step by step, what each step leaves the trees holding ({@link Fact}), and the widget the run
 * puts the keyboard in ({@link Built#focus}). The scripts are in {@link ReaderScripts};
 * {@link ReaderDriver} ({@code limn-demo --reader <id>}) runs one in a window of its own on a
 * guest, and {@code ReaderStepsTest} runs every one headlessly, failing on a step that changes
 * nothing a reader could be told or leaves one of its facts untrue.
 *
 * <p>Those entries, and only those, speak the run's language: their captions, their labels, the
 * mark on a calendar day and the two sentences the announcement entry says come from
 * {@link GalleryStrings}, so a pt-BR reader pass hears no English. The entries' data — the
 * table's ranges, the tree's files — is not translated, for the reason {@link Fact} gives.
 */
public final class AccessibilityGallery {

    /**
     * An entry built: the root widget, and what to do once it has been laid out — open the
     * combo, show the dialog, drop the menu — which cannot happen before a first frame gave the
     * anchor a box. {@code afterFirstFrame} runs on the UI thread with the root bound to a scene.
     *
     * @param root           the scene's root widget
     * @param afterFirstFrame what to do after the first frame; a no-op for a static entry
     * @param focus          the widget a reader run puts the keyboard in once the entry is laid
     *                       out, or {@code null} for an entry no run drives
     */
    public record Built(Widget<?> root, Runnable afterFirstFrame, Widget<?> focus) {

        /** A static entry: nothing to open. */
        public Built(Widget<?> root) {
            this(root, () -> { });
        }

        /** An entry that opens something and names no widget for a reader run to focus. */
        public Built(Widget<?> root, Runnable afterFirstFrame) {
            this(root, afterFirstFrame, null);
        }

        /**
         * A static entry a reader run drives.
         *
         * @param root  the scene's root widget
         * @param focus the widget the run puts the keyboard in after the first layout
         * @return the entry built
         */
        public static Built focusing(Widget<?> root, Widget<?> focus) {
            return new Built(root, () -> { }, java.util.Objects.requireNonNull(focus, "focus"));
        }
    }

    /**
     * One thing a person does at the keyboard during a reader run: a key with its modifiers, or a
     * character typed. Sent through the scene's own input path — the path a person's keys take —
     * so every platform hears the same sequence, and a Wayland session, which takes no injected
     * input, hears it too.
     *
     * @param key       the key code from {@link limn.input.Keys}, or {@code -1} for a typed character
     * @param modifiers {@code Keys.MOD_*} bits, where {@link #COMMAND} stands for the platform's
     *                  command modifier and is resolved when the step is sent
     * @param codepoint the character typed, or {@code -1} for a key
     * @param label     what the step does to the widget, as the step line prints it and a guest
     *                  recipe's snapshot label says it
     * @param facts     what the published trees hold once the step is done, which makes the
     *                  label checkable: {@code ReaderStepsTest} fails a step whose facts are not
     *                  true, so a label that says the opposite of what the key does is found
     *                  before a recipe is written against it
     */
    public record Step(int key, int modifiers, int codepoint, String label, List<Fact> facts) {

        /** @throws NullPointerException for a missing label or fact list */
        public Step {
            java.util.Objects.requireNonNull(label, "label");
            facts = List.copyOf(facts);
        }

        /**
         * The command modifier, whichever the platform's is: {@code Accelerator.commandModifier()}
         * when the step is sent, so a script declares Cmd/Ctrl once and a test on Linux CI and a
         * run on the macOS guest each send their own.
         */
        public static final int COMMAND = 1 << 16;

        /**
         * @param key   the key code
         * @param label what it does
         * @return a key pressed and released with no modifier
         */
        public static Step press(int key, String label) {
            return new Step(key, 0, -1, label, List.of());
        }

        /**
         * @param key       the key code
         * @param modifiers {@code Keys.MOD_*} bits, {@link #COMMAND} included
         * @param label     what it does
         * @return a chord pressed and released
         */
        public static Step chord(int key, int modifiers, String label) {
            return new Step(key, modifiers, -1, label, List.of());
        }

        /**
         * @param character what is typed
         * @param label     what it does
         * @return a character typed, as an input method commits one
         */
        public static Step type(char character, String label) {
            return new Step(-1, 0, character, label, List.of());
        }

        /**
         * @param expected what the trees hold once this step is done
         * @return this step with those facts
         */
        public Step expecting(Fact... expected) {
            return new Step(key, modifiers, codepoint, label, List.of(expected));
        }

        /** @return the keys as a step line names them: {@code SHIFT+TAB}, {@code CMD+UP}, {@code '5'} */
        public String keys() {
            if (codepoint >= 0) {
                return "'" + Character.toString(codepoint) + "'";
            }
            StringBuilder out = new StringBuilder();
            if ((modifiers & COMMAND) != 0) {
                out.append("CMD+");
            }
            if ((modifiers & limn.input.Keys.MOD_CONTROL) != 0) {
                out.append("CTRL+");
            }
            if ((modifiers & limn.input.Keys.MOD_ALT) != 0) {
                out.append("ALT+");
            }
            if ((modifiers & limn.input.Keys.MOD_SHIFT) != 0) {
                out.append("SHIFT+");
            }
            return out.append(keyName(key)).toString();
        }

        /** @return the modifier bits sent, with {@link #COMMAND} resolved for this platform */
        public int resolvedModifiers() {
            int bits = modifiers & ~COMMAND;
            return (modifiers & COMMAND) != 0
                    ? bits | limn.components.Accelerator.commandModifier() : bits;
        }

        /**
         * Sends this step to a scene: the press and the release with the input batch that
         * dispatches them, or the character and its batch. UI thread.
         *
         * @param scene the scene the entry is bound to
         */
        public void sendTo(Scene scene) {
            if (codepoint >= 0) {
                drive(scene).charTyped(codepoint);
            } else {
                drive(scene).keyEvent(key, true, false, resolvedModifiers());
                drive(scene).keyEvent(key, false, false, resolvedModifiers());
            }
            drive(scene).inputBatchEnded();
        }

        private static String keyName(int key) {
            return switch (key) {
                case limn.input.Keys.DOWN -> "DOWN";
                case limn.input.Keys.UP -> "UP";
                case limn.input.Keys.LEFT -> "LEFT";
                case limn.input.Keys.RIGHT -> "RIGHT";
                case limn.input.Keys.HOME -> "HOME";
                case limn.input.Keys.END -> "END";
                case limn.input.Keys.PAGE_UP -> "PAGE_UP";
                case limn.input.Keys.PAGE_DOWN -> "PAGE_DOWN";
                case limn.input.Keys.TAB -> "TAB";
                case limn.input.Keys.ENTER -> "ENTER";
                case limn.input.Keys.ESCAPE -> "ESCAPE";
                case limn.input.Keys.SPACE -> "SPACE";
                case limn.input.Keys.DELETE -> "DELETE";
                case limn.input.Keys.BACKSPACE -> "BACKSPACE";
                case limn.input.Keys.F4 -> "F4";
                case limn.input.Keys.F10 -> "F10";
                default -> key >= limn.input.Keys.A && key <= limn.input.Keys.Z
                        ? Character.toString(key) : "KEY" + key;
            };
        }
    }

    /**
     * One thing a step's label claims, as the published trees must show it once the step is done:
     * which node the reader stands on, which node holds the keyboard, which row is selected, or
     * that some node is there at all, with its role, its name and the states it has and has not.
     *
     * <p>Names, descriptions and values are written in English, the language the labels are, and
     * are compared only in a run built in English; a run in another language (the guests' pt-BR)
     * compares the roles, the states and the rows, whose first cell holds data no language
     * translates. A fact never names a platform constant: it is the toolkit's own tree.
     *
     * @param subject     which node the fact is about
     * @param role        the role that node has, or {@code null} for any ({@link Subject#ROW}: a row)
     * @param name        its name, or {@code null} for any
     * @param row         the name of the first cell of the row the node sits in, or {@code null};
     *                    for {@link Subject#ROW}, the row itself
     * @param description its description, or {@code null} for any
     * @param value       its value's text, or {@code null} for any
     * @param with        states it must have
     * @param without     states it must not have
     */
    public record Fact(Subject subject, Accessible.Role role, String name, String row,
                       String description, String value, java.util.Set<Accessible.State> with,
                       java.util.Set<Accessible.State> without) {

        /** Which node a fact is about. */
        public enum Subject {
            /**
             * Where the reader stands: the entry's window's effective focus, the active
             * descendant when there is one (read across into a popup's own window)
             * and the focused node otherwise.
             */
            CURSOR,
            /** The node holding the keyboard in the entry's window. */
            FOCUSED,
            /** A row, found by the name of its first cell. */
            ROW,
            /** Some node in a window still open, whichever. */
            ANY
        }

        /** Copies the state sets. */
        public Fact {
            java.util.Objects.requireNonNull(subject, "subject");
            with = with.isEmpty() ? java.util.Set.of() : java.util.Set.copyOf(with);
            without = without.isEmpty() ? java.util.Set.of() : java.util.Set.copyOf(without);
        }

        /**
         * @param role the role of the node the reader stands on
         * @param name its name
         * @return the fact
         */
        public static Fact cursor(Accessible.Role role, String name) {
            return new Fact(Subject.CURSOR, role, name, null, null, null, java.util.Set.of(),
                    java.util.Set.of());
        }

        /**
         * @param role the role of the node holding the keyboard
         * @param name its name
         * @return the fact
         */
        public static Fact focused(Accessible.Role role, String name) {
            return new Fact(Subject.FOCUSED, role, name, null, null, null, java.util.Set.of(),
                    java.util.Set.of());
        }

        /**
         * @param firstCell the name of the row's first cell
         * @return the fact about that row
         */
        public static Fact row(String firstCell) {
            return new Fact(Subject.ROW, Accessible.Role.ROW, null, firstCell, null, null,
                    java.util.Set.of(), java.util.Set.of());
        }

        /**
         * @param role the role of a node some open window publishes
         * @param name its name
         * @return the fact
         */
        public static Fact shown(Accessible.Role role, String name) {
            return new Fact(Subject.ANY, role, name, null, null, null, java.util.Set.of(),
                    java.util.Set.of());
        }

        /**
         * @param firstCell the name of the first cell of the row the node sits in
         * @return this fact, about a node in that row
         */
        public Fact inRow(String firstCell) {
            return new Fact(subject, role, name, firstCell, description, value, with, without);
        }

        /**
         * @param text the node's description
         * @return this fact, with the description
         */
        public Fact described(String text) {
            return new Fact(subject, role, name, row, text, value, with, without);
        }

        /**
         * @param text the text of the node's value
         * @return this fact, with the value
         */
        public Fact valued(String text) {
            return new Fact(subject, role, name, row, description, text, with, without);
        }

        /**
         * @param states states the node has
         * @return this fact, with them
         */
        public Fact with(Accessible.State... states) {
            java.util.Set<Accessible.State> all = new java.util.HashSet<>(with);
            all.addAll(List.of(states));
            return new Fact(subject, role, name, row, description, value, all, without);
        }

        /**
         * @param states states the node does not have
         * @return this fact, without them
         */
        public Fact without(Accessible.State... states) {
            java.util.Set<Accessible.State> all = new java.util.HashSet<>(without);
            all.addAll(List.of(states));
            return new Fact(subject, role, name, row, description, value, with, all);
        }

        @Override
        public String toString() {
            StringBuilder out = new StringBuilder(switch (subject) {
                case CURSOR -> "the reader stands on";
                case FOCUSED -> "the keyboard is in";
                case ROW -> "the row";
                case ANY -> "a window shows";
            });
            if (role != null && subject != Subject.ROW) {
                out.append(' ').append(role);
            }
            if (name != null) {
                out.append(" \"").append(name).append('"');
            }
            if (row != null) {
                out.append(subject == Subject.ROW ? " of \"" : " in the row of \"").append(row)
                        .append('"');
            }
            if (description != null) {
                out.append(" described \"").append(description).append('"');
            }
            if (value != null) {
                out.append(" valued \"").append(value).append('"');
            }
            if (!with.isEmpty()) {
                out.append(" with ").append(new java.util.TreeSet<>(with));
            }
            if (!without.isEmpty()) {
                out.append(" without ").append(new java.util.TreeSet<>(without));
            }
            return out.toString();
        }
    }

    /**
     * What a reader run drives on an entry: the short name the driver and the guest
     * recipes use, and the steps in order. The widget the run focuses first is the entry's
     * {@link Built#focus}.
     *
     * @param id    the name {@code --reader} takes, stable for the recipes written against it
     * @param steps the steps, each changing what is published or announcing something
     */
    public record ReaderScript(String id, List<Step> steps) {

        /** @throws IllegalArgumentException for an empty script or a blank id */
        public ReaderScript {
            if (id.isBlank() || steps.isEmpty()) {
                throw new IllegalArgumentException("a reader script has an id and steps: " + id);
            }
            steps = List.copyOf(steps);
        }
    }

    /**
     * One named scene.
     *
     * @param name      what the entry is called, in a failure message and everywhere an entry is
     *                  identified: {@code main}'s argument, an exemption's key, the title of the
     *                  window a headless test binds it to. English, and stable. What the picker
     *                  <em>shows</em> is {@link #label()}, which for an entry a reader run drives
     *                  is the run's language
     * @param covers    the component classes whose accessibility hooks the scene exercises
     * @param publishes the roles the scene promises to put in the tree — what makes a cover
     *                  claim checkable: an entry that says it shows an open menu and publishes
     *                  no {@code MENU} has shown nothing, and the invariants alone would pass it
     * @param factory   builds the scene afresh each time, so a palette or a locale set before
     *                  the call is what the scene is built under
     * @param reader    what a reader run drives on it, or {@code null} for an entry no run drives
     */
    public record Entry(String name, List<Class<?>> covers, List<Accessible.Role> publishes,
                        Supplier<Built> factory, ReaderScript reader) {

        /** An entry no reader run drives. */
        public Entry(String name, List<Class<?>> covers, List<Accessible.Role> publishes,
                     Supplier<Built> factory) {
            this(name, covers, publishes, factory, null);
        }

        /** @return a fresh build of this entry */
        public Built build() {
            return factory.get();
        }

        /**
         * @return what to show for this entry: the reader catalogue's name for one a reader run
         *         drives, so the picker a reader is pointed at is in the run's language too
         *        , and the entry's own name for one no run drives
         */
        public I18nString label() {
            return GalleryStrings.label(name);
        }
    }

    /** The picker's width in the runnable window, in points. */
    private static final float PICKER_WIDTH = 240;

    /** The runnable window, in logical points. */
    private static final int WIDTH = 960;
    private static final int HEIGHT = 640;

    /**
     * A transparent square, for every control that wants an icon: what the icon looks like is
     * not an accessible fact, and a real glyph would drag a rasteriser into a headless test.
     */
    private static final Icon BLANK_ICON = (pixels, dark) ->
            new Image(pixels, pixels, new byte[pixels * pixels * 4]);

    /** A transparent picture, for the same reason. */
    private static final Image BLANK_PICTURE = new Image(16, 16, new byte[16 * 16 * 4]);

    private AccessibilityGallery() {
    }

    /** @return every entry, in the order the picker lists them */
    public static List<Entry> entries() {
        return List.of(
                new Entry("Labels and headings", List.of(Label.class),
                        List.of(Role.LABEL, Role.HEADING),
                        AccessibilityGallery::labels),
                new Entry("Buttons", List.of(Button.class),
                        List.of(Role.BUTTON),
                        AccessibilityGallery::buttons),
                new Entry("Check boxes and switches", List.of(Checkbox.class),
                        List.of(Role.CHECK_BOX, Role.SWITCH),
                        AccessibilityGallery::checkboxes),
                new Entry("Radio buttons in a group", List.of(RadioButton.class),
                        List.of(Role.RADIO_GROUP, Role.RADIO_BUTTON),
                        AccessibilityGallery::radios),
                new Entry("Segmented control", List.of(SegmentedControl.class),
                        List.of(Role.RADIO_GROUP, Role.RADIO_BUTTON),
                        AccessibilityGallery::segmented),
                new Entry("Sliders", List.of(Slider.class),
                        List.of(Role.SLIDER),
                        AccessibilityGallery::sliders),
                new Entry("Expanders", List.of(Expander.class),
                        List.of(Role.BUTTON, Role.GROUP),
                        AccessibilityGallery::expanders),
                new Entry("Badges", List.of(Badge.class),
                        List.of(Role.LABEL),
                        AccessibilityGallery::badges),
                new Entry("Avatars and a group", List.of(Avatar.class, AvatarGroup.class),
                        List.of(Role.IMAGE, Role.GROUP),
                        AccessibilityGallery::avatars),
                new Entry("Cards", List.of(Card.class),
                        List.of(Role.GROUP, Role.HEADING, Role.LABEL, Role.BUTTON),
                        AccessibilityGallery::cards),
                new Entry("Print preview", List.of(limn.print.PrintPreview.class),
                        List.of(Role.GROUP, Role.SCROLL_PANE),
                        AccessibilityGallery::printPreview),
                new Entry("Range sliders", List.of(RangeSlider.class),
                        List.of(Role.SLIDER),
                        AccessibilityGallery::rangeSliders),
                new Entry("Spinners", List.of(Spinner.class),
                        List.of(Role.SPIN_BUTTON),
                        AccessibilityGallery::spinners),
                new Entry("Progress bars", List.of(ProgressBar.class),
                        List.of(Role.PROGRESS_BAR),
                        AccessibilityGallery::progress),
                new Entry("Text field with a placeholder", List.of(TextField.class),
                        List.of(Role.TEXT_FIELD),
                        AccessibilityGallery::textFieldWithPlaceholder),
                new Entry("Text field with a value", List.of(TextField.class),
                        List.of(Role.TEXT_FIELD, Role.BUTTON),
                        AccessibilityGallery::textFieldWithValue),
                new Entry("Text field with a mask", List.of(TextField.class),
                        List.of(Role.TEXT_FIELD),
                        AccessibilityGallery::textFieldWithMask),
                // A form's two states (ADR 074): a required field still empty, one that holds an
                // error with its message, and the error fixed. The states are the ones no reader
                // had heard from this toolkit before the field published them.
                new Entry("Fields, required and invalid", List.of(TextField.class),
                        List.of(Role.TEXT_FIELD),
                        AccessibilityGallery::fieldStates, ReaderScripts.FIELD_STATES),
                new Entry("Password field", List.of(PasswordField.class),
                        List.of(Role.PASSWORD_FIELD, Role.SWITCH),
                        AccessibilityGallery::passwordField),
                new Entry("Search field", List.of(SearchField.class),
                        List.of(Role.SEARCH_FIELD),
                        AccessibilityGallery::searchField),
                new Entry("Text area", List.of(TextArea.class, ScrollBar.class),
                        List.of(Role.TEXT_AREA, Role.SCROLL_BAR),
                        AccessibilityGallery::textArea),
                new Entry("Combo box, closed", List.of(ComboBox.class),
                        List.of(Role.COMBO_BOX),
                        () -> comboBox(false)),
                new Entry("Combo box, open", List.of(ComboBox.class),
                        List.of(Role.COMBO_BOX, Role.LIST, Role.LIST_ITEM),
                        () -> comboBox(true)),
                // The combo's open list had no reader script on any platform; this is the one its
                // runs drive (2026-09-23), in the entry's own presentation.
                new Entry("Combo box, driven", List.of(ComboBox.class), List.of(Role.COMBO_BOX),
                        AccessibilityGallery::comboDriven, ReaderScripts.COMBO),
                // The editable combo (ADR 051): typed into, filtered, walked and picked from, with
                // the keyboard in its field throughout.
                new Entry("Combo box, editable", List.of(ComboBox.class),
                        List.of(Role.COMBO_BOX, Role.TEXT_FIELD),
                        AccessibilityGallery::comboEditable, ReaderScripts.COMBO_EDITABLE),
                // The combo holding many (ADR 052): its list stays down while Space toggles, and
                // its field's value is the count and every name.
                new Entry("Combo box, many", List.of(ComboBox.class), List.of(Role.COMBO_BOX),
                        AccessibilityGallery::comboMany, ReaderScripts.COMBO_MANY),
                // The same, editable: the text only filters, Enter toggles, and the field tells
                // the selection as its description.
                new Entry("Combo box, many, editable", List.of(ComboBox.class),
                        List.of(Role.COMBO_BOX, Role.TEXT_FIELD),
                        AccessibilityGallery::comboManyEditable, ReaderScripts.COMBO_MANY_EDITABLE),
                new Entry("List view with rows", List.of(ListView.class, ScrollBar.class),
                        List.of(Role.LIST, Role.LIST_ITEM, Role.SCROLL_BAR),
                        AccessibilityGallery::listView),
                // The list's MULTI mode (decision 136) had a headless contract and no scene a
                // reader could be pointed at; this is the one its reader run drives.
                new Entry("List view, several selected", List.of(ListView.class),
                        List.of(Role.LIST, Role.LIST_ITEM),
                        AccessibilityGallery::listViewMulti, ReaderScripts.LIST_MULTI),
                new Entry("Table with a header and rows", List.of(Table.class),
                        List.of(Role.TABLE, Role.COLUMN_HEADER, Role.ROW, Role.CELL,
                                Role.SWITCH),
                        AccessibilityGallery::table, ReaderScripts.TABLE),
                // What a table shows when it holds no row (ADR 075): its message, which describes
                // it, and a button that is not a row, reached by Tab and by the reader's own moves.
                new Entry("Table with nothing to show", List.of(Table.class),
                        List.of(Role.TABLE, Role.COLUMN_HEADER, Role.BUTTON),
                        AccessibilityGallery::emptyTable, ReaderScripts.EMPTY_TABLE),
                // TREE and TREE_ITEM since the AT-SPI numbers came off the Fedora guest on
                // 2026-09-13 (ADR 044 §4). The static outline; the entry after it is the one a
                // reader run drives.
                new Entry("Tree, one branch open", List.of(limn.components.tree.Tree.class),
                        List.of(Role.TREE, Role.TREE_ITEM),
                        AccessibilityGallery::tree),
                new Entry("Tree with branches that load", List.of(limn.components.tree.Tree.class),
                        List.of(Role.TREE, Role.TREE_ITEM, Role.BUTTON),
                        AccessibilityGallery::treeThatLoads, ReaderScripts.TREE_LOADING),
                // The one entry that speaks: nothing else in the gallery announces anything, so
                // the three bridges' announcement paths had no scene to be heard on (brief item 4
                // of the phase-3 fix round).
                new Entry("Announcements", List.of(Button.class), List.of(Role.BUTTON),
                        AccessibilityGallery::announcing, ReaderScripts.ANNOUNCEMENT),
                new Entry("Calendar grid", List.of(CalendarView.class),
                        List.of(Role.TABLE, Role.COLUMN_HEADER, Role.ROW, Role.CELL, Role.BUTTON),
                        AccessibilityGallery::calendar, ReaderScripts.CALENDAR),
                new Entry("Date field, segmented", List.of(DateField.class),
                        List.of(Role.GROUP, Role.SPIN_BUTTON),
                        AccessibilityGallery::dateField, ReaderScripts.DATE_FIELD),
                new Entry("Date picker, open", List.of(DatePicker.class),
                        List.of(Role.GROUP, Role.SPIN_BUTTON, Role.BUTTON, Role.TABLE, Role.CELL),
                        AccessibilityGallery::datePicker),
                // Closed, so the field a reader arrives at is checked as it stands in a form:
                // named by the caption bound to the picker, carrying the popup state and the
                // verb that opens it (decisions 18 and 55, 2026-09-14). The open
                // entry above never checked it, because everything under its overlay is not
                // published focusable.
                new Entry("Date picker, closed", List.of(DatePicker.class),
                        List.of(Role.GROUP, Role.SPIN_BUTTON, Role.BUTTON),
                        AccessibilityGallery::datePickerClosed, ReaderScripts.DATE_PICKER),
                new Entry("Tabbed pane", List.of(TabbedPane.class),
                        List.of(Role.TAB_LIST, Role.TAB, Role.TAB_PANEL),
                        AccessibilityGallery::tabbedPane),
                // The list of every tab (ADR 068 §4), opened with Alt+Down from a strip that
                // overflows, walked, closed from and chosen from (2026-10-16).
                new Entry("Tab list", List.of(TabbedPane.class), List.of(Role.TAB_LIST, Role.TAB),
                        AccessibilityGallery::tabList, ReaderScripts.TAB_LIST),
                new Entry("Menu bar", List.of(MenuBar.class),
                        List.of(Role.MENU_BAR, Role.MENU_ITEM),
                        AccessibilityGallery::menuBar),
                // Menus in a window of their own take the OS keyboard, where a combo's list and a
                // calendar do not; these two are what the reader runs hear that on (2026-09-29),
                // beside a native menu, before anything is grafted.
                new Entry("Menu bar, driven", List.of(MenuBar.class),
                        List.of(Role.MENU_BAR, Role.MENU_ITEM),
                        AccessibilityGallery::menuBarDriven, ReaderScripts.MENU_BAR),
                new Entry("Context menu, driven", List.of(ContextMenus.class, PopupMenu.class),
                        List.of(Role.GROUP),
                        AccessibilityGallery::contextMenuDriven, ReaderScripts.CONTEXT_MENU),
                new Entry("Context menu region", List.of(ContextMenus.class),
                        List.of(Role.GROUP),
                        AccessibilityGallery::contextRegion),
                new Entry("Popup menu, open", List.of(PopupMenu.class),
                        List.of(Role.MENU, Role.MENU_ITEM),
                        AccessibilityGallery::popupMenu),
                new Entry("Popover, open", List.of(Popover.class, Button.class),
                        List.of(Role.BUTTON, Role.GROUP, Role.TEXT_FIELD),
                        AccessibilityGallery::popover),
                // The same popover closed, opened by its button and walked in its window of its
                // own: Tab cycling inside, a field typed into, Escape back to the button (ADR 075).
                new Entry("Popover, driven", List.of(Popover.class, Button.class),
                        List.of(Role.BUTTON),
                        AccessibilityGallery::popoverDriven, ReaderScripts.POPOVER),
                new Entry("Dialog, in its own window", List.of(Dialog.class),
                        List.of(Role.DIALOG),
                        () -> dialog(false)),
                new Entry("Dialog, in the scene", List.of(Dialog.class),
                        List.of(Role.DIALOG),
                        () -> dialog(true)),
                new Entry("Scroll view with offscreen content",
                        List.of(ScrollView.class, ScrollBar.class),
                        List.of(Role.SCROLL_PANE, Role.SCROLL_BAR),
                        AccessibilityGallery::scrollView),
                new Entry("Split pane", List.of(SplitPane.class),
                        List.of(Role.SPLIT_PANE, Role.SPLITTER),
                        AccessibilityGallery::splitPane),
                new Entry("Separators", List.of(Separator.class),
                        List.of(Role.SEPARATOR),
                        AccessibilityGallery::separators),
                new Entry("Tool bar", List.of(ToolBar.class),
                        List.of(Role.TOOL_BAR, Role.BUTTON, Role.SEPARATOR),
                        AccessibilityGallery::toolBar),
                new Entry("Breadcrumbs", List.of(Breadcrumbs.class),
                        List.of(Role.GROUP, Role.BUTTON, Role.LABEL),
                        AccessibilityGallery::breadcrumbs),
                // The three bars of ADR 088 as a reader meets them when the box is narrow: the
                // commands that left a tool bar reached through its "More", a selection bar named
                // by its count, and the levels a trail hid said by its "…" before it is opened.
                new Entry("Tool bar, too narrow", List.of(ToolBar.class),
                        List.of(Role.TOOL_BAR, Role.BUTTON),
                        AccessibilityGallery::toolBarNarrow, ReaderScripts.TOOL_BAR),
                // The other way: the box widens while the keyboard is on the "More", which goes.
                new Entry("Tool bar that gets room", List.of(ToolBar.class),
                        List.of(Role.TOOL_BAR, Role.BUTTON),
                        AccessibilityGallery::toolBarGetsRoom, ReaderScripts.TOOL_BAR_ROOM),
                new Entry("Selection bar over a list", List.of(ToolBar.class, ListView.class),
                        List.of(Role.TOOL_BAR, Role.BUTTON, Role.LIST, Role.LIST_ITEM),
                        AccessibilityGallery::selectionBar, ReaderScripts.SELECTION_BAR),
                new Entry("Breadcrumbs, too narrow", List.of(Breadcrumbs.class),
                        List.of(Role.GROUP, Role.BUTTON, Role.LABEL),
                        AccessibilityGallery::breadcrumbsNarrow, ReaderScripts.BREADCRUMBS),
                new Entry("Image with a description", List.of(ImageView.class),
                        List.of(Role.IMAGE),
                        AccessibilityGallery::images),
                new Entry("Video with its controls", List.of(VideoView.class, MediaControls.class),
                        List.of(Role.VIDEO, Role.TOOL_BAR),
                        AccessibilityGallery::video),
                new Entry("3D viewport", List.of(Viewport3D.class),
                        List.of(Role.CANVAS),
                        AccessibilityGallery::viewport),
                new Entry("Colour picker", List.of(ColorPicker.class),
                        List.of(Role.COLOR_CHOOSER, Role.SLIDER, Role.TAB_LIST),
                        AccessibilityGallery::colorPicker),
                new Entry("Colour picker button, closed", List.of(ColorPickerButton.class),
                        List.of(Role.BUTTON),
                        () -> colorPickerButton(false)),
                new Entry("Colour picker button, open",
                        List.of(ColorPickerButton.class, ColorPicker.class, Dialog.class),
                        List.of(Role.BUTTON, Role.DIALOG, Role.COLOR_CHOOSER),
                        () -> colorPickerButton(true)),
                new Entry("Charts", List.of(BarChart.class, LineChart.class, DonutChart.class),
                        List.of(Role.CHART, Role.CHART_SERIES),
                        AccessibilityGallery::charts));
    }

    /** @return every entry a reader run drives, in the order {@link #entries()} lists them */
    public static List<Entry> readerEntries() {
        return entries().stream().filter(entry -> entry.reader() != null).toList();
    }

    /**
     * @param id a reader script's id, as {@code --reader} takes it
     * @return the entry that script drives
     * @throws IllegalArgumentException when no entry has a script of that id
     */
    public static Entry readerEntry(String id) {
        for (Entry entry : readerEntries()) {
            if (entry.reader().id().equals(id)) {
                return entry;
            }
        }
        throw new IllegalArgumentException("no reader script named \"" + id + "\"; the scripts are "
                + readerEntries().stream().map(entry -> entry.reader().id()).toList());
    }

    /**
     * The popovers of the entries that hang one from a button, which is all of them the tree holds:
     * a popover is no widget until it is open, so {@link #present} reaches it through its button.
     */
    private static final java.util.Map<Button, Popover> POPOVERS = new java.util.WeakHashMap<>();

    /**
     * Presents every surface under {@code root} that can float above the page — a combo's list,
     * a date picker's calendar, a menu bar's cascade, a colour button's dialog, a button's
     * popover — in {@code mode}: what a reader run's {@code --presentation} asks, and what the verb
     * ratchet's second run does. Set before the scene is bound, so whatever opens later opens
     * there.
     *
     * @param root the entry's root
     * @param mode where those surfaces open
     */
    public static void present(Widget<?> root, DisplayMode mode) {
        if (root instanceof ComboBox<?> combo) {
            combo.setDisplayMode(mode);
        } else if (root instanceof DatePicker picker) {
            picker.setDisplayMode(mode);
        } else if (root instanceof MenuBar bar) {
            bar.setDisplayMode(mode);
        } else if (root instanceof ColorPickerButton button) {
            button.setPickerDisplayMode(mode);
        } else if (root instanceof Button button && POPOVERS.containsKey(button)) {
            POPOVERS.get(button).setDisplayMode(mode);
        }
        for (Widget<?> child : root.children()) {
            present(child, mode);
        }
    }

    /**
     * @param name an entry's name
     * @return the entry
     * @throws IllegalArgumentException when no entry has that name
     */
    public static Entry entry(String name) {
        for (Entry entry : entries()) {
            if (entry.name().equals(name)) {
                return entry;
            }
        }
        throw new IllegalArgumentException("no gallery entry named \"" + name + "\"");
    }

    // ------------------------------------------------------------------------------ the entries

    private static Built labels() {
        Column page = page();
        page.add(new Label("Account").setRole(Label.Role.TITLE));
        page.add(new Label("A heading is a label with the title role; a reader offers it as a "
                + "landmark to jump to.").setWrap(true));
        page.add(new Label("Secondary text").setMuted(true));
        return new Built(page);
    }

    private static Built buttons() {
        Column page = page();
        page.add(new Button("Save"));
        page.add(new Button("Discard").setStyle(Button.Style.SECONDARY));
        // Icon only: the tooltip is what a reader hears, so an icon-only button always has one.
        Button iconOnly = new Button().setIcon(BLANK_ICON);
        iconOnly.setTooltip("Refresh");
        page.add(iconOnly);
        Button disabled = new Button("Publish");
        disabled.setEnabled(false);
        page.add(disabled);
        return new Built(page);
    }

    private static Built checkboxes() {
        Column page = page();
        page.add(new Checkbox(Checkbox.Variant.BOX, "Send me a copy"));
        page.add(new Checkbox(Checkbox.Variant.BOX, "Remember this device").setChecked(true));
        page.add(new Checkbox(Checkbox.Variant.SWITCH, "Notifications"));
        page.add(new Checkbox(Checkbox.Variant.SWITCH, "Dark mode").setChecked(true));
        Checkbox locked = new Checkbox(Checkbox.Variant.BOX, "Managed by your organisation")
                .setChecked(true);
        locked.setEnabled(false);
        page.add(locked);
        return new Built(page);
    }

    private static Built radios() {
        Column page = page();
        RadioButton small = new RadioButton("Small");
        RadioButton medium = new RadioButton("Medium");
        RadioButton large = new RadioButton("Large");
        new ButtonGroup().add(small).add(medium).add(large).setSelectedIndex(1);
        // The column holding the members is what the caption names, and a named column is a
        // node; saying what kind is what makes a reader announce "Size, radio group".
        Column group = new Column();
        group.gap(6);
        group.add(small);
        group.add(medium);
        group.add(large);
        group.setAccessibleRole(Role.RADIO_GROUP);
        page.add(new Field("Size", group));
        return new Built(page);
    }

    private static Built segmented() {
        Column page = page();
        page.add(new Field("Period",
                new SegmentedControl(List.of("Day", "Week", "Month")).setSelectedIndex(0)));
        // Narrow enough to overflow, so the two chevrons and a scrolled-away segment are on show.
        // The slot sits in a row of its own, because the page column would stretch it to the
        // page's width; and the caption is bound to the control, not to the box around it.
        SegmentedControl wide = new SegmentedControl(List.of(
                "January", "February", "March", "April", "May", "June"));
        Row slot = new Row();
        slot.add(SizedBox.ofWidth(160, wide));
        page.add(new Field(I18nString.literal("Month, overflowing its slot"), wide, slot));
        return new Built(page);
    }

    private static Built sliders() {
        Column page = page();
        page.add(new Field("Volume", new Slider(0, 100).setValue(30)));
        page.add(new Field("Brightness, in steps", new Slider(0, 10).setStep(1).setValue(5)));
        Slider locked = new Slider(0, 100).setValue(40);
        locked.setEnabled(false);
        page.add(new Field("Contrast, locked", locked));
        return new Built(page);
    }

    private static Built expanders() {
        Column page = page();
        // One on its own with a summary, open; three in a group that keeps one open.
        Column filters = new Column();
        filters.add(new Checkbox(Checkbox.Variant.BOX, "In stock"));
        filters.add(new Checkbox(Checkbox.Variant.BOX, "On sale"));
        page.add(new Expander("Filters", filters).setSummary("2 available").setExpanded(true));
        ExpanderGroup group = new ExpanderGroup();
        for (String[] section : new String[][] {
                {"Shipping", "Delivered in three to five working days."},
                {"Returns", "Returned within thirty days, unused."},
                {"Warranty", "Two years against defects."}}) {
            Expander expander = new Expander(section[0], new Label(section[1]));
            group.add(expander);
            page.add(expander);
        }
        group.setExpandedIndex(0);
        Expander locked = new Expander("Locked", new Label("Not reachable"));
        locked.setEnabled(false);
        page.add(locked);
        return new Built(page);
    }

    private static Built badges() {
        Column page = page();
        // A word in each tone, a count past what it shows, a count named by the application, and
        // a dot with the name a reader hears in its place: static texts, none focusable.
        Row tones = new Row();
        tones.gap(8);
        tones.add(new Badge("Paid").setTone(Tone.SUCCESS));
        tones.add(new Badge("Overdue").setTone(Tone.DANGER));
        tones.add(new Badge(BLANK_ICON, I18nString.literal("Synced")).setTone(Tone.INFO));
        page.add(tones);
        Row counts = new Row();
        counts.gap(8);
        counts.add(Badge.ofCount(128).setTone(Tone.DANGER));
        counts.add(Badge.ofCount(3).setTone(Tone.ACCENT).setAccessibleName("3 unread"));
        counts.add(Badge.dot(I18nString.literal("Unread")).setTone(Tone.ACCENT));
        page.add(counts);
        return new Built(page);
    }

    private static Built printPreview() {
        // A document of three pages in a preview: one group, named for what it is and described
        // by the page in the middle of its view and the count, around the scroll view of sheets.
        limn.print.Document order = limn.print.Document.of(limn.print.Paper.A5)
                .title("Order 4512")
                .footer(info -> new Label("Page " + info.number() + " of " + info.count()));
        Column lines = new Column();
        for (int i = 1; i <= 60; i++) {
            lines.add(new Label("Line " + i));
        }
        order.add(lines);
        Column page = page();
        page.add(Expanded.of(new limn.print.PrintPreview(order), 1));
        return new Built(page);
    }

    private static Built avatars() {
        Column page = page();
        // One standing alone, an image named by the person; one beside the name it repeats, out
        // of the tree; and a group past its limit, one node described by every name.
        page.add(new Avatar("Ana Lima"));
        Row contact = new Row();
        contact.gap(8);
        contact.add(new Avatar("Rui Costa").setImage(BLANK_PICTURE).setAccessibleIgnored(true));
        contact.add(new Label("Rui Costa"));
        page.add(contact);
        AvatarGroup approvers = new AvatarGroup(new Avatar("Ana Lima"), new Avatar("Rui Costa"),
                new Avatar("Mei Chen"), new Avatar("Omar Haddad"), new Avatar("Lena Vogel"));
        approvers.setMaxShown(3).setAccessibleName("Approvers");
        page.add(approvers);
        return new Built(page);
    }

    private static Built popover() {
        Column page = page();
        // A tool bar's Filter button and the popover it opens: a named group holding a field and a
        // check box, the keyboard in the field, the button saying it opened a popup.
        Button filter = new Button("Filter");
        Column panel = new Column();
        panel.gap(8);
        panel.add(new Field("Customer contains", new TextField().setText("Kestrel")));
        panel.add(new Checkbox(Checkbox.Variant.BOX, "Overdue only"));
        Popover popover = new Popover(panel).setAccessibleName("Filter orders").attachTo(filter);
        page.add(filter);
        return new Built(page, () -> popover.showFor(filter));
    }

    private static Built popoverDriven() {
        Column page = page();
        Button filter = new Button(GalleryStrings.FILTER);
        Column panel = new Column();
        panel.gap(8);
        panel.add(new Field(GalleryStrings.CUSTOMER_CONTAINS, new TextField()));
        panel.add(new Checkbox(Checkbox.Variant.BOX, GalleryStrings.OVERDUE_ONLY));
        POPOVERS.put(filter, new Popover(panel).setAccessibleName(GalleryStrings.FILTER_ORDERS).attachTo(filter));
        page.add(filter);
        return Built.focusing(page, filter);
    }

    private static Built emptyTable() {
        Column page = page();
        record Order(String number, String customer) {
        }
        Table<Order> table = new Table<>(List.of(
                limn.components.table.Column.text(GalleryStrings.ORDER_NUMBER, Order::number).width(120),
                limn.components.table.Column.text(GalleryStrings.CUSTOMER, Order::customer)
                        .width(240).weight(1)));
        table.setRows(List.of());
        Column nothing = new Column();
        nothing.gap(12).crossAlignment(Flex.CrossAlignment.CENTER);
        Label noMatch = new Label(GalleryStrings.NO_MATCH).setStrong(true);
        nothing.add(noMatch);
        nothing.add(new Button(GalleryStrings.CLEAR_FILTER).setStyle(Button.Style.SECONDARY));
        table.setEmptyContent(nothing, noMatch);
        page.add(new Field(GalleryStrings.ORDERS, table, SizedBox.ofHeight(240, table)));
        return Built.focusing(page, table);
    }

    private static Built cards() {
        Column page = page();
        // A titled card, a group named by its heading; one with no title, which is transparent; a
        // card clicked as a whole, a button; and one clicked above its footer, a group of its
        // button and the footer's actions.
        page.add(new Card(new Label("Office furniture, delivered every Monday."))
                .setTitle("Harbor Lane Supplies").setSubtitle("Customer since 2019"));
        page.add(new Card(new Label("Twelve open orders")));
        Card template = new Card().setTitle("Invoice").setSubtitle("From a customer's order");
        template.onActivate(() -> { });
        page.add(template);
        Card invoice = new Card(new Label("Three items, due on Friday.")).setTitle("Invoice 1042")
                .setSubtitle("Harbor Lane Supplies").setFooter(new Button("Hold"), new Button("Approve"));
        invoice.setAccessibleDescription("$1,240.00, due on Friday");
        invoice.onActivate(() -> { });
        page.add(invoice);
        return new Built(page);
    }

    private static Built rangeSliders() {
        Column page = page();
        page.add(new Field("Price", new RangeSlider(0, 1000).setStep(10).setValues(200, 600)));
        page.add(new Field("Nights, at least two", new RangeSlider(1, 30).setStep(1).setMinimumGap(2)
                .setValues(3, 7)));
        RangeSlider locked = new RangeSlider(0, 100).setValues(20, 80);
        locked.setEnabled(false);
        page.add(new Field("Age, locked", locked));
        return new Built(page);
    }

    private static Built spinners() {
        Column page = page();
        page.add(new Field("Quantity", new Spinner(0, 99, 1).setValue(1)));
        page.add(new Field("Opacity", new Spinner(0, 1, 0.25).setValue(0.5)));
        page.add(new Field("Departure", Spinner.time().setValue(7 * 60 + 30)));
        // Parked at its maximum, so the gallery carries a spinner whose upper arrow cannot move
        // the value and is published without ENABLED and with no PRESS (decision 69), beside three
        // whose arrows are both live. Until this one there was no spinner at a bound anywhere in
        // the gallery, which is why VerbPolicyRatchetTest's dead-arrow skip could be struck
        // without a single line of any transcript moving -- and also why nothing in that suite
        // would have noticed had the narrowing been written the wrong way round. It is the
        // "Contrast, locked" slider's role on the sliders page: a state variant, not a fourth
        // widget.
        page.add(new Field("Servings, at the maximum", new Spinner(1, 8, 1).setValue(8)));
        // And one at its minimum, because a fixture at max ratchets one predicate and the other
        // three spinners here sit strictly inside their ranges: with the narrowing of the LOWER
        // arrow backed out the ratchet stayed BUILD SUCCESSFUL while the same sabotage on the
        // upper one cost six of its tests. A fresh spinner is at min by the constructor, which is
        // exactly what this entry relies on and why it takes no setValue.
        page.add(new Field("Servings, at the minimum", new Spinner(1, 8, 1)));
        return new Built(page);
    }

    private static Built progress() {
        Column page = page();
        page.add(new Field("Upload", new ProgressBar().setProgress(0.4f)));
        page.add(new Field("Connecting", new ProgressBar().setIndeterminate(true)));
        return new Built(page);
    }

    private static Built textFieldWithPlaceholder() {
        Column page = page();
        TextField name = new TextField().setPlaceholder("First and last name");
        page.add(new Field("Name", name));
        return new Built(page);
    }

    private static Built textFieldWithMask() {
        Column page = page();
        // The literals write themselves and are read as part of the text. The pattern is syntax a
        // reader cannot word, so the application says what each field expects in its own words:
        // the field's helper line, which a reader hears as the field's description.
        page.add(new Field("Serial number", new TextField().setMask("AAA-0000-**").setText("KLM42"))
                .setHelperText("Three letters, four digits and two characters"));
        page.add(new Field("Reference", new TextField().setMask("00.000.000/0000"))
                .setHelperText("Fourteen digits"));
        return new Built(page);
    }

    private static Built textFieldWithValue() {
        Column page = page();
        TextField email = new TextField().setText("ada@example.com");
        page.add(new Field("Email", email));
        // A trailing button is an operable control, so it is given a name of its own.
        TextField city = new TextField().setText("Lisbon");
        city.setTrailingButton(BLANK_ICON, I18nString.literal("Clear city"), () -> city.setText(""));
        page.add(new Field("City", city));
        TextField code = new TextField().setText("12345").setValidation(Validation.ERROR);
        page.add(new Field("Postal code", code));
        return new Built(page);
    }

    /**
     * Two required fields of an address: the email still empty under its helper, the postal code
     * holding four digits and the error that says five. Typing the fifth digit fixes it, and the
     * line goes back to the helper.
     */
    private static Built fieldStates() {
        Column page = page();
        TextField email = new TextField();
        page.add(new Field(GalleryStrings.EMAIL, email).setRequired(true)
                .setHelperText(GalleryStrings.EMAIL_HELP));
        TextField code = new TextField().setText("1234");
        Field postal = new Field(GalleryStrings.POSTAL_CODE, code).setRequired(true)
                .setHelperText(GalleryStrings.POSTAL_CODE_HELP);
        postal.setValidation(Validation.ERROR, GalleryStrings.POSTAL_CODE_SHORT.format(4));
        code.onChange(text -> {
            if (text.matches("\\d{5}")) {
                postal.clearValidation();
            } else {
                postal.setValidation(Validation.ERROR, GalleryStrings.POSTAL_CODE_SHORT.format(text.length()));
            }
        });
        page.add(postal);
        return Built.focusing(page, email);
    }

    private static Built passwordField() {
        Column page = page();
        PasswordField password = new PasswordField();
        password.setText("correct horse");
        Checkbox reveal = new Checkbox(Checkbox.Variant.SWITCH, "Show password");
        reveal.onChange(password::setRevealed);
        Row row = new Row();
        row.gap(12).crossAlignment(Flex.CrossAlignment.CENTER);
        row.add(Expanded.of(password, 1));
        row.add(reveal);
        page.add(new Field(I18nString.literal("Password"), password, row));
        return new Built(page);
    }

    private static Built searchField() {
        Column page = page();
        SearchField search = new SearchField();
        search.setText("invoices");
        page.add(new Field("Search", search));
        return new Built(page);
    }

    private static Built textArea() {
        Column page = page();
        TextArea notes = new TextArea();
        notes.setText("""
                Line one of the notes.
                Line two, which is long enough that it runs past the right edge of the field \
                and gives the horizontal bar something to do.
                Line three.
                Line four.
                Line five.
                Line six.
                Line seven.
                Line eight.""");
        page.add(new Field(I18nString.literal("Notes"), notes, SizedBox.ofHeight(120, notes)));
        return new Built(page);
    }

    private static Built comboBox(boolean open) {
        Column page = page();
        ComboBox<String> combo = new ComboBox<>(List.of("Portuguese", "English", "French", "German"));
        combo.setSelectedIndex(1);
        page.add(new Field("Language", combo));
        return new Built(page, open ? combo::open : () -> { });
    }

    /**
     * A combo a reader run opens, walks, commits and dismisses: six of the gallery's ranges, Andes
     * selected, under the translated caption, so a pt-BR pass hears no English but the ranges'
     * own names, which are data.
     */
    private static Built comboDriven() {
        Column page = page();
        ComboBox<String> combo = new ComboBox<>(List.of(
                "Alps", "Andes", "Atlas", "Carpathians", "Caucasus", "Himalayas"));
        combo.setSelectedIndex(1);
        page.add(new Field(GalleryStrings.MOUNTAIN_RANGES, combo));
        return Built.focusing(page, combo);
    }

    private static Built comboEditable() {
        Column page = page();
        ComboBox<String> combo = new ComboBox<>(List.of(
                "Alps", "Andes", "Atlas", "Carpathians", "Caucasus", "Himalayas")).setEditable(true);
        combo.setSelectedIndex(1);
        page.add(new Field(GalleryStrings.MOUNTAIN_RANGES, combo));
        return Built.focusing(page, combo.children().get(0));
    }

    private static Built comboMany() {
        Column page = page();
        ComboBox<String> combo = new ComboBox<>(List.of(
                "Alps", "Andes", "Atlas", "Carpathians", "Caucasus", "Himalayas"))
                .setSelectionMode(SelectionMode.MULTI).setSelectedIndices(1, 3);
        page.add(new Field(GalleryStrings.MOUNTAIN_RANGES, combo));
        return Built.focusing(page, combo);
    }

    private static Built comboManyEditable() {
        Column page = page();
        ComboBox<String> combo = new ComboBox<>(List.of(
                "Alps", "Andes", "Atlas", "Carpathians", "Caucasus", "Himalayas"))
                .setSelectionMode(SelectionMode.MULTI).setEditable(true);
        page.add(new Field(GalleryStrings.MOUNTAIN_RANGES, combo));
        return Built.focusing(page, combo.children().get(0));
    }

    private static Built listView() {
        Column page = page();
        ListView<Item> list = rows(
                "Alps", "Andes", "Atlas", "Carpathians", "Caucasus", "Himalayas", "Pyrenees",
                "Rockies", "Urals", "Zagros");
        list.setSelectedIndex(2);
        page.add(new Field(I18nString.literal("Mountain ranges"), list, SizedBox.ofHeight(160, list)));
        return new Built(page);
    }

    /**
     * The same ranges in {@code MULTI}, where the keyboard cursor is apart from the selection:
     * Space takes the cursor row out of the selection and leaves the cursor on it, Shift extends a
     * range and the command modifier with A takes every row. Its caption is the run's language,
     * as every entry a reader is driven over.
     */
    private static Built listViewMulti() {
        Column page = page();
        ListView<Item> list = rows(
                "Alps", "Andes", "Atlas", "Carpathians", "Caucasus", "Himalayas", "Pyrenees",
                "Rockies", "Urals", "Zagros");
        list.setSelectionMode(SelectionMode.MULTI);
        list.setSelectedIndex(2);
        page.add(new Field(GalleryStrings.MOUNTAIN_RANGES, list,
                SizedBox.ofHeight(300, list)));
        return Built.focusing(page, list);
    }

    /**
     * A tree with one branch open, a closed branch beside it and a leaf: the three states a row
     * can be in, which is what a reader has to be able to tell apart.
     */
    private static Built tree() {
        Column page = page();
        record Node(String name, List<Node> kids) {
        }
        List<Node> roots = List.of(
                new Node("Europe", List.of(new Node("Alps", List.of()),
                        new Node("Pyrenees", List.of()))),
                new Node("Asia", List.of(new Node("Himalayas", List.of()))),
                new Node("Africa", List.of()));
        limn.components.tree.Tree<Node> tree = new limn.components.tree.Tree<>(
                new limn.components.tree.Tree.Model<Node>() {
                    @Override
                    public List<Node> roots() {
                        return roots;
                    }

                    @Override
                    public List<Node> children(Node node) {
                        return node.kids();
                    }

                    @Override
                    public limn.scene.Widget<?> cellFor(Node node) {
                        return new limn.components.Label(node.name());
                    }
                });
        tree.expand(roots.get(0));
        tree.setSelected(roots.get(0).kids().get(0));
        page.add(new Field(I18nString.literal("Mountains by region"), tree,
                SizedBox.ofHeight(180, tree)));
        return new Built(page);
    }

    /**
     * A folder tree the way a file browser holds one, for the reader run that replaced
     * {@code --scene tree-reader}'s scene: two folders open, a closed one with children, a
     * folder whose children have to be fetched ("Remote"), one whose fetch finds nothing
     * ("Trash", which shows an "Empty" line) and one that is empty from the start ("Empty
     * folder").
     * The first rows are the ones that scene had, in its order, so the step numbers the 2026-09-13
     * guest recipes wait on still land where their labels say. A row's cell is an application's
     * composite — a label with an icon, a count against the trailing edge, and an "Open" button on
     * a document — because a row that names itself from such a cell is what the Fedora baseline
     * found silent (TREE-ROW-NAME). A fetch takes {@code limn.demo.treeLoadMillis} (600 ms unless
     * set), long enough for the busy row to be announced before the next step.
     */
    private static Built treeThatLoads() {
        Column page = page();
        record File(String name, List<File> kids) {
            static File leaf(String name) {
                return new File(name, List.of());
            }
        }
        File documents = new File("Documents", List.of(
                new File("Reports", List.of(
                        File.leaf("Q3 regional revenue and headcount, consolidated (final).pdf"),
                        File.leaf("2026.pdf"))),
                File.leaf("meeting notes from the Tuesday planning session.md")));
        File media = new File("Media", List.of(File.leaf("clip.mp4"),
                File.leaf("cover artwork, 4000 by 4000, before the crop.png")));
        File remote = new File("Remote", List.of());
        File trash = new File("Trash", List.of());
        File empty = new File("Empty folder", List.of());
        java.util.Map<File, List<File>> fetched = java.util.Map.of(
                remote, List.of(File.leaf("index.json"), File.leaf("manifest.json"),
                        new File("thumbnails", List.of(File.leaf("01.png"), File.leaf("02.png")))),
                trash, List.of());
        List<File> roots = List.of(documents, media, remote, trash, empty);
        limn.components.tree.Tree<File> tree = new limn.components.tree.Tree<>(
                new limn.components.tree.Tree.Model<File>() {
                    @Override
                    public List<File> roots() {
                        return roots;
                    }

                    @Override
                    public List<File> children(File file) {
                        // A folder nobody has read answers null, which keeps its triangle.
                        return fetched.containsKey(file) ? null : file.kids();
                    }

                    @Override
                    public boolean isLeaf(File file) {
                        return file != empty && limn.components.tree.Tree.Model.super.isLeaf(file);
                    }

                    @Override
                    public limn.concurrent.Work<List<File>> load(File file) {
                        List<File> found = fetched.getOrDefault(file, List.of());
                        return Ui.work(progress -> {
                            try {
                                Thread.sleep(Long.getLong("limn.demo.treeLoadMillis", 600));
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                            }
                            return found;
                        });
                    }

                    @Override
                    public Widget<?> cellFor(File file) {
                        Label text = new Label(file.name()).setIcon(BLANK_ICON);
                        Row row = new Row();
                        row.gap(8).crossAlignment(Flex.CrossAlignment.CENTER);
                        row.add(Expanded.of(text));
                        if (!file.kids().isEmpty()) {
                            row.add(new Label(String.valueOf(file.kids().size())).setMuted(true));
                        } else if (file.name().endsWith(".pdf")) {
                            row.add(new Button(GalleryStrings.OPEN).setStyle(Button.Style.SECONDARY));
                        }
                        return row;
                    }
                });
        tree.setSelectionMode(SelectionMode.MULTI);
        tree.expand(documents);
        tree.expand(documents.kids().get(0));
        page.add(new Field(GalleryStrings.FILES, tree,
                SizedBox.ofHeight(320, tree)));
        return Built.focusing(page, tree);
    }

    /**
     * A table as an application uses one: several rows selected in {@code MULTI}, a footer
     * summarising two columns, and a widget column whose switches are named — "Visited" is
     * what a reader hears for the control, and it says which column it stands in without the
     * header (its transcript is the committed golden {@code table.txt}).
     */
    private static Built table() {
        Column page = page();
        record Range(String name, String continent, int summit, boolean visited) {
        }
        Table<Range> table = new Table<>(List.of(
                limn.components.table.Column.text(GalleryStrings.RANGE, Range::name)
                        .width(120).weight(1).footerCount(),
                limn.components.table.Column.text(GalleryStrings.CONTINENT, Range::continent)
                        .width(150),
                limn.components.table.Column.numeric(GalleryStrings.SUMMIT, Range::summit)
                        .width(100).footerMax(),
                limn.components.table.Column.<Range>widget(GalleryStrings.VISITED, range ->
                        new Checkbox(Checkbox.Variant.SWITCH, GalleryStrings.VISITED)
                                .setChecked(range.visited())).width(140).sortable(false)));
        table.setRows(List.of(
                new Range("Alps", "Europe", 4808, true),
                new Range("Andes", "South America", 6961, false),
                new Range("Atlas", "Africa", 4167, false),
                new Range("Carpathians", "Europe", 2655, true),
                new Range("Caucasus", "Europe", 5642, false),
                new Range("Himalayas", "Asia", 8849, false),
                new Range("Pyrenees", "Europe", 3404, true),
                new Range("Rockies", "North America", 4401, false),
                new Range("Urals", "Europe", 1895, false),
                new Range("Zagros", "Asia", 4409, false)));
        table.setSelectionMode(SelectionMode.MULTI);
        table.setSelectedRows(0, 2, 3); // the lead in view, so nothing scrolls before it is read
        page.add(new Field(GalleryStrings.MOUNTAIN_RANGES, table,
                SizedBox.ofHeight(240, table)));
        return Built.focusing(page, table);
    }

    /**
     * The month grid, wearing what a form asks of it: a bound, a filter and a mark, so a reader can
     * be checked against a day that is refused as well as against one that is not.
     */
    /**
     * The one entry that makes the application speak: two buttons whose handlers call
     * {@code Scene#announce}, one politely and one assertively.
     *
     * <p>Nothing else in the gallery announces anything, so the three bridges' announcement paths
     * — a UIA notification, an AT-SPI {@code Announcement} and an {@code NSAccessibility}
     * announcement posted on the window — had no scene to be heard on, and a VoiceOver run meant
     * to hear an announcement posted on the window had nothing to press. An announcement is the
     * application speaking rather than a property of a node, so it cannot be reached by walking a
     * tree: a run has to press something.
     *
     * <p>Both politeness levels, because the platforms map them to different values and a run that
     * heard only one would leave the other unread. The buttons are ordinary buttons: what is being
     * exercised is the scene's own path, not a widget's.
     *
     * <p><b>The two announced strings are the reason the entries' own strings are translated</b>
     * (since 2026-09-15). Every other entry's English was a caption or a label — a word beside a
     * widget, which a pt-BR run hears as a name — while these two are the only strings in the
     * gallery a reader speaks as a <em>sentence</em>, straight through from the application, and a
     * pt-BR pass heard them in English. They come from {@link GalleryStrings} like every other word
     * a reader run is driven over, and {@code ReaderEntryLanguageTest} hears them in both
     * languages.
     */
    private static Built announcing() {
        Column page = page();
        Button save = new Button(GalleryStrings.SAVE);
        save.onAction(() -> save.scene().announce(GalleryStrings.SAVED,
                Accessible.Politeness.POLITE));
        Button stop = new Button(GalleryStrings.STOP);
        stop.onAction(() -> stop.scene().announce(GalleryStrings.STOPPED,
                Accessible.Politeness.ASSERTIVE));
        page.add(save);
        page.add(stop);
        return Built.focusing(page, save);
    }

    private static Built calendar() {
        Column page = page();
        CalendarView calendar = new CalendarView();
        calendar.setVisibleMonth(java.time.LocalDate.of(2026, 9, 9));
        calendar.setSelectedDate(java.time.LocalDate.of(2026, 9, 15));
        calendar.setShowWeekNumbers(true);
        calendar.setMinDate(java.time.LocalDate.of(2026, 9, 2));
        calendar.setDateFilter(day -> day.getDayOfWeek() != java.time.DayOfWeek.SUNDAY);
        calendar.setDayMarks(day -> day.getDayOfMonth() == 21
                ? DayMark.of(Theme.current().danger(), GalleryStrings.HOLIDAY)
                : null);
        page.add(new Field(GalleryStrings.DELIVERY_DATE, calendar));
        return Built.focusing(pinnedForReaders(page), calendar);
    }

    /**
     * Three fields: one that is only a date, one that carries a clock as well, and one left empty,
     * so a reader is checked against the date's segments, the clock's after them, and a segment
     * that holds no number (its value is a word).
     */
    private static Built dateField() {
        Column page = page();
        DateField date = new DateField();
        date.setDate(java.time.LocalDate.of(2026, 9, 9));
        page.add(new Field(GalleryStrings.INVOICE_DATE, date));
        DateField moment = new DateField().setGranularity(DateField.Granularity.MINUTE);
        moment.setDateTime(java.time.LocalDateTime.of(2026, 9, 9, 14, 30));
        page.add(new Field(GalleryStrings.APPOINTMENT, moment));
        page.add(new Field(GalleryStrings.DUE_DATE, new DateField()));
        return Built.focusing(pinnedForReaders(page), date);
    }

    /** The picker with its calendar open, in the scene so the whole tree is in one window. */
    private static Built datePicker() {
        Column page = page();
        DatePicker picker = new DatePicker();
        picker.setDate(java.time.LocalDate.of(2026, 9, 9));
        picker.setDisplayMode(limn.components.DisplayMode.IN_SCENE);
        page.add(new Field("Start date", picker));
        // Opened after the first layout, for the reason every open-popup entry here is: the overlay
        // hangs from the picker's place in the scene, and a picker that has not been laid out has
        // none yet.
        return new Built(pinnedForReaders(page), picker::open);
    }

    /**
     * A single picker and a period, both closed and both captioned: the caption names the single
     * picker's field, and the period's group with its two ends named for themselves.
     */
    private static Built datePickerClosed() {
        Column page = page();
        DatePicker picker = new DatePicker();
        picker.setDate(java.time.LocalDate.of(2026, 9, 9));
        page.add(new Field(GalleryStrings.DELIVERY_DATE, picker));
        DatePicker stay = DatePicker.ofRange();
        stay.setRange(new limn.components.date.DateRange(
                java.time.LocalDate.of(2026, 9, 14), java.time.LocalDate.of(2026, 9, 25)));
        page.add(new Field(GalleryStrings.STAY, stay));
        return Built.focusing(pinnedForReaders(page), picker.field());
    }

    /**
     * Pins {@link limn.demo.DocumentationDay} on every date widget under {@code root} (a calendar
     * names its today cell ", today" and a field steps an empty segment from today, so an entry on
     * the real clock spoke differently on each guest and each day). In the entries rather than in
     * whatever runs them, so the gallery window a reader is pointed at, the headless tests and the
     * reader driver all build the same tree; these scenes are not published as samples, so the
     * pinned clock is copied into nobody's application.
     *
     * <p>The language is <b>not</b> pinned here (this replaced the en-US the entries declared from
     * 2026-09-14): an entry speaks the process's, so the reader driver's pt-BR — the guests' reader
     * language — reaches every widget string, and the headless tests' English stays theirs. Since
     * 2026-09-15 the captions follow it too: an entry a reader run drives takes its captions,
     * labels and marks from {@link GalleryStrings}, so a pt-BR pass is monolingual and an English
     * one is unchanged.
     */
    private static Widget<?> pinnedForReaders(Widget<?> root) {
        limn.demo.DocumentationDay.pin(root);
        return root;
    }

    private static Built tabbedPane() {
        Column page = page();
        TabbedPane tabs = new TabbedPane();
        Column general = new Column();
        general.gap(8);
        general.add(new Checkbox(Checkbox.Variant.SWITCH, "Open at login"));
        tabs.addTab("General", general);
        Column privacy = new Column();
        privacy.gap(8);
        privacy.add(new Checkbox(Checkbox.Variant.BOX, "Share usage statistics"));
        tabs.addTab("Privacy", privacy);
        tabs.addTab("About", new Label("Version 1.0").setWrap(true));
        page.add(SizedBox.ofHeight(200, tabs));
        // Closable, and moved with command+Shift+Page Up and Page Down: each tab carries its close
        // button, and a move is said aloud.
        TabbedPane documents = new TabbedPane().setTabsClosable(true);
        for (String name : List.of("Report.txt", "Notes.txt", "Budget.txt")) {
            documents.addTab(name, new Label("The text of " + name).setWrap(true));
        }
        page.add(SizedBox.ofHeight(160, documents));
        return new Built(page);
    }

    private static Built tabList() {
        Column page = page();
        // Narrow, so the strip overflows and the list button is there; closable, so the list
        // offers each row's close and Delete.
        TabbedPane documents = new TabbedPane().setTabsClosable(true);
        // Named by month, in no language, so a run in any language says only its own words.
        for (int month = 1; month <= 8; month++) {
            String name = String.format(java.util.Locale.ROOT, "2026-%02d.csv", month);
            documents.addTab(name, new Label(name));
        }
        page.add(new SizedBox(200, 160, documents)); // overflows with a tab closed as before
        return Built.focusing(page, firstFocusable(documents));
    }

    /** The first widget that takes the keyboard under {@code at}: a strip's selected tab. */
    private static Widget<?> firstFocusable(Widget<?> at) {
        if (at.isFocusable()) {
            return at;
        }
        for (Widget<?> child : at.children()) {
            Widget<?> found = firstFocusable(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Built menuBar() {
        Column page = page();
        Menu file = new Menu();
        file.addItem("New", () -> { });
        file.addItem("Open…", () -> { });
        file.addSeparator();
        file.addItem("Quit", () -> { });
        Menu view = new Menu();
        view.addCheck("Status bar", true, shown -> { });
        MenuBar bar = new MenuBar();
        bar.addMenu("File", 'F', file);
        bar.addMenu("View", 'V', view);
        page.add(bar);
        page.add(new Label("Alt or F10 moves to the menu bar.").setMuted(true));
        return new Built(page);
    }

    private static Built menuBarDriven() {
        Column page = page();
        Menu file = new Menu();
        file.addItem(GalleryStrings.NEW.get(), () -> { });
        file.addItem(GalleryStrings.OPEN_FILE.get(), () -> { });
        file.addSeparator();
        file.addItem(GalleryStrings.QUIT.get(), () -> { });
        Menu view = new Menu();
        view.addCheck(GalleryStrings.STATUS_BAR.get(), true, shown -> { });
        MenuBar bar = new MenuBar();
        String fileTitle = GalleryStrings.FILE.get();
        String viewTitle = GalleryStrings.VIEW.get();
        bar.addMenu(fileTitle, fileTitle.charAt(0), file);
        bar.addMenu(viewTitle, viewTitle.charAt(0), view);
        TextField notes = new TextField();
        page.add(bar);
        page.add(new Field(GalleryStrings.NOTES, notes));
        return Built.focusing(page, notes);
    }

    private static Built contextMenuDriven() {
        Column page = page();
        Button draft = new Button(GalleryStrings.DRAFT.get());
        Widget<?> region = ContextMenus.attach(draft,
                () -> {
                    Menu menu = new Menu();
                    menu.addItem(GalleryStrings.CUT.get(), () -> { });
                    menu.addItem(GalleryStrings.COPY.get(), () -> { });
                    // Disabled, as a Paste with nothing to paste: the arrows stop on it and a
                    // reader says so.
                    menu.add(MenuItem.of(GalleryStrings.PASTE.get(), () -> { }).setEnabled(false));
                    menu.addSeparator();
                    Menu transform = new Menu();
                    transform.addItem(GalleryStrings.UPPER_CASE.get(), () -> { });
                    transform.addItem(GalleryStrings.LOWER_CASE.get(), () -> { });
                    menu.addSubmenu(GalleryStrings.TRANSFORM.get(), transform);
                    return menu;
                });
        page.add(region);
        return Built.focusing(page, draft);
    }

    private static Built contextRegion() {
        Column page = page();
        Widget<?> region = ContextMenus.attach(
                new Label("Right-click, or press the menu key, for options").setWrap(true),
                AccessibilityGallery::editingMenu);
        region.setAccessibleName("Draft");
        page.add(region);
        return new Built(page);
    }

    private static Built popupMenu() {
        Column page = page();
        Button anchor = new Button("Options");
        page.add(anchor);
        return new Built(page, () -> {
            new PopupMenu(editingMenu()).showFor(anchor);
        });
    }

    private static Menu editingMenu() {
        Menu menu = new Menu();
        menu.addItem("Cut", () -> { });
        menu.addItem("Copy", () -> { });
        menu.addItem("Paste", () -> { });
        menu.addSeparator();
        Menu transform = new Menu();
        transform.addItem("Upper case", () -> { });
        transform.addItem("Lower case", () -> { });
        menu.addSubmenu("Transform", transform);
        return menu;
    }

    private static Built dialog(boolean inScene) {
        Column page = page();
        Button opener = new Button("Discard draft…");
        page.add(opener);
        return new Built(page, () -> {
            Dialog dialog = new Dialog("Discard the draft?",
                    "The text you typed will be lost. This cannot be undone.")
                    .addButton("Keep", "keep")
                    .addPrimaryButton("Discard", "discard")
                    .setCancelResult("keep");
            if (inScene) {
                dialog.setDisplayMode(DisplayMode.IN_SCENE);
            }
            dialog.show(opener);
        });
    }

    private static Built scrollView() {
        Column page = page();
        Column tall = new Column();
        tall.gap(8).crossAlignment(Flex.CrossAlignment.STRETCH);
        for (int i = 1; i <= 24; i++) {
            tall.add(new Button("Chapter " + i));
        }
        ScrollView scroll = new ScrollView(tall);
        scroll.setAccessibleName("Chapters");
        page.add(SizedBox.ofHeight(180, scroll));
        return new Built(page);
    }

    private static Built splitPane() {
        Column page = page();
        Column left = new Column();
        left.gap(8);
        left.add(new Label("Folders").setRole(Label.Role.TITLE));
        left.add(new Button("Inbox"));
        Column right = new Column();
        right.gap(8);
        right.add(new Label("Messages").setRole(Label.Role.TITLE));
        right.add(new Button("Reply"));
        SplitPane split = SplitPane.horizontal(pad(left), pad(right)).setRatio(0.35f)
                .setDividerFocusable(true);
        page.add(SizedBox.ofHeight(200, split));
        return new Built(page);
    }

    private static Built separators() {
        Column page = page();
        page.add(new Label("Above the rule"));
        page.add(Separator.horizontal());
        page.add(new Label("Below the rule"));
        Row row = new Row();
        row.gap(12);
        row.add(new Label("Left"));
        row.add(Separator.vertical());
        row.add(new Label("Right"));
        page.add(SizedBox.ofHeight(32, row));
        return new Built(page);
    }

    private static Built toolBar() {
        Column page = page();
        ToolBar bar = new ToolBar();
        bar.addItem(iconButton("Bold"));
        bar.addItem(iconButton("Italic"));
        bar.addSeparator();
        bar.addItem(iconButton("Insert link"));
        page.add(bar);
        return new Built(page);
    }

    private static Built breadcrumbs() {
        Column page = page();
        Breadcrumbs<String> crumbs = new Breadcrumbs<>();
        crumbs.setPath(List.of("Clients", "ACME", "Order 123"));
        page.add(crumbs);
        return new Built(page);
    }

    private static Built toolBarNarrow() {
        Column page = page();
        // Five commands in a box that holds two and the "More": the two short ones are pinned and
        // each of the other three is far wider than the room they leave, so which three are in
        // the menu does not depend on a font's widths.
        Button create = new Button(GalleryStrings.BAR_NEW).setStyle(Button.Style.TERTIARY);
        Button open = new Button(GalleryStrings.BAR_OPEN).setStyle(Button.Style.TERTIARY);
        Button export = new Button(GalleryStrings.BAR_EXPORT).setStyle(Button.Style.TERTIARY);
        Button print = new Button(GalleryStrings.BAR_PRINT).setStyle(Button.Style.TERTIARY);
        print.onAction(() -> print.scene().announce(GalleryStrings.BAR_PRINTED,
                Accessible.Politeness.POLITE));
        Button share = new Button(GalleryStrings.BAR_SHARE).setStyle(Button.Style.TERTIARY);
        ToolBar bar = new ToolBar();
        bar.addItem(create).addItem(open).addItem(export).addItem(print).addItem(share);
        bar.setPinned(create, true).setPinned(open, true);
        page.add(narrow(240, bar));
        return Built.focusing(page, create);
    }

    private static Built toolBarGetsRoom() {
        Column page = page();
        // Four commands in a bar held to a width that keeps two and the "More". The first of the
        // two in the menu lifts the limit, so the bar takes its natural width, every command fits
        // and the "More" goes while the keyboard, which the menu gave back to it, is on it. Two
        // come back, so the one standing where the button was is not the last of the bar.
        Button create = new Button(GalleryStrings.BAR_NEW).setStyle(Button.Style.TERTIARY);
        Button open = new Button(GalleryStrings.BAR_OPEN).setStyle(Button.Style.TERTIARY);
        Button showAll = new Button(GalleryStrings.BAR_SHOW_ALL).setStyle(Button.Style.TERTIARY);
        Button export = new Button(GalleryStrings.BAR_EXPORT).setStyle(Button.Style.TERTIARY);
        ToolBar bar = new ToolBar();
        bar.addItem(create).addItem(open).addItem(showAll).addItem(export);
        bar.setPinned(create, true).setPinned(open, true);
        bar.setMaxWidth(240);
        showAll.onAction(() -> bar.setMaxWidth(Constraints.UNBOUNDED_LIMIT));
        Row row = new Row();
        row.add(bar);
        page.add(row);
        return Built.focusing(page, create);
    }

    private static Built selectionBar() {
        Column page = page();
        ListView<Item> list = rows(
                "Alps", "Andes", "Atlas", "Carpathians", "Caucasus", "Himalayas", "Pyrenees",
                "Rockies", "Urals", "Zagros");
        list.setSelectionMode(SelectionMode.MULTI);
        list.setSelectedIndex(2);
        SelectionBar bar = new SelectionBar(list);
        bar.addAction(new Button(GalleryStrings.ROWS_EXPORT).setStyle(Button.Style.TERTIARY));
        bar.addAction(new Button(GalleryStrings.ROWS_ARCHIVE).setStyle(Button.Style.TERTIARY));
        page.add(bar);
        page.add(new Field(GalleryStrings.MOUNTAIN_RANGES, list, SizedBox.ofHeight(300, list)));
        return Built.focusing(page, list);
    }

    private static Built breadcrumbsNarrow() {
        Column page = page();
        // Five levels in a box that holds the first, the "…" and the last, with room to spare, and
        // not the long fourth beside them: the three in the middle are hidden whatever the font.
        List<I18nString> path = List.of(GalleryStrings.CRUMB_CLIENTS, GalleryStrings.CRUMB_REGION,
                GalleryStrings.CRUMB_OPEN_ORDERS, GalleryStrings.CRUMB_MONTH, GalleryStrings.CRUMB_ORDER);
        Breadcrumbs<I18nString> crumbs = new Breadcrumbs<>();
        crumbs.setPath(path);
        crumbs.onNavigate(level -> crumbs.setPath(path.subList(0, path.indexOf(level) + 1)));
        page.add(narrow(340, crumbs));
        return Built.focusing(page, crumbs.children().get(0)); // the first level's button
    }

    private static Built images() {
        Column page = page();
        // #region guide:a11y-image
        ImageView logo = new ImageView(BLANK_PICTURE).setFit(ImageView.Fit.CONTAIN)
                .setPreferredSize(96, 64);
        logo.setAccessibleName(new I18nString("about.logo", "Limn logo"));
        logo.setAccessibleDescription(new I18nString("about.logoDescription",
                "A monogram on a rounded square"));
        page.add(logo);
        Label caption = new Label("Illustration repeated by the caption beside it");
        ImageView decorative = new ImageView(BLANK_PICTURE).setPreferredSize(48, 48);
        // A picture the text beside it already describes is decoration, and is left out.
        decorative.setAccessibleIgnored(true);
        // #endregion
        Row row = new Row();
        row.gap(12).crossAlignment(Flex.CrossAlignment.CENTER);
        row.add(decorative);
        row.add(caption);
        page.add(row);
        return new Built(page);
    }

    private static Built video() {
        Column page = page();
        VideoView video = new VideoView().setPreferredSize(320, 180).setControlsVisible(true);
        video.setAccessibleName("Sample clip");
        page.add(video);
        return new Built(page);
    }

    private static Built viewport() {
        Column page = page();
        Viewport3D viewport = new Viewport3D().setPreferredSize(320, 200);
        viewport.setAccessibleName("Model preview");
        viewport.setAccessibleDescription("A cube; drag to orbit, scroll to zoom");
        page.add(viewport);
        return new Built(page);
    }

    private static Built colorPicker() {
        Column page = page();
        ColorPicker picker = new ColorPicker().setColor(Color.rgb(0x22C55E));
        picker.setAccessibleName("Accent colour");
        page.add(picker);
        return new Built(page);
    }

    private static Built colorPickerButton(boolean open) {
        Column page = page();
        ColorPickerButton button = new ColorPickerButton(Color.rgb(0xF59E0B));
        button.setText("Highlight");
        button.setDialogTitle(I18nString.literal("Highlight colour"));
        page.add(button);
        return new Built(page, open ? button::openPicker : () -> { });
    }

    private static Built charts() {
        Column page = page();
        BarChart bars = new BarChart();
        bars.setTitle("Revenue by quarter");
        bars.setLabels("Q1", "Q2", "Q3", "Q4");
        bars.addSeries(ChartSeries.of("Direct", 120, 145, 132, 168));
        bars.addSeries(ChartSeries.of("Partner", 80, 92, 105, 99));
        page.add(SizedBox.ofHeight(160, bars));
        LineChart lines = new LineChart();
        lines.setTitle("Latency");
        lines.setLabels("00", "06", "12", "18");
        lines.addSeries(ChartSeries.of("p50", 24, 26, 30, 27));
        lines.addSeries(ChartSeries.of("p99", 62, 71, 88, 74));
        page.add(SizedBox.ofHeight(160, lines));
        DonutChart donut = new DonutChart();
        donut.setTitle("Traffic sources");
        donut.setLabels("Direct", "Search", "Social");
        donut.addSeries(ChartSeries.of("Sessions", 42, 31, 27));
        page.add(SizedBox.ofHeight(160, donut));
        return new Built(page);
    }

    // ------------------------------------------------------------------------------ the helpers

    /** A page: a padded column that stretches its rows, which is what every entry sits in. */
    private static Column page() {
        Column column = new Column();
        column.gap(12).crossAlignment(Flex.CrossAlignment.STRETCH);
        return column;
    }

    /** {@code content} held to {@code width} in a page that stretches what it holds. */
    private static Widget<?> narrow(float width, Widget<?> content) {
        Row row = new Row();
        row.add(SizedBox.ofWidth(width, content));
        return row;
    }

    private static Widget<?> pad(Widget<?> content) {
        return new Padding(Insets.all(12), content);
    }


    /** An icon-only button, named by its tooltip, which is what an icon-only button always has. */
    private static Button iconButton(String name) {
        Button button = new Button().setIcon(BLANK_ICON).setStyle(Button.Style.SECONDARY);
        button.setTooltip(name);
        return button;
    }

    /** One row of {@link #rows}: the text a cell paints, and the name the list gives it. */
    private record Item(String text, I18nString name) {
    }

    /**
     * Rows that paint their own text and declare nothing, which is the flagship list case: the
     * name a reader hears comes from {@link ListView#setItemName}, handed back by reference from
     * the item, which holds it.
     */
    private static ListView<Item> rows(String... texts) {
        List<Item> items = new ArrayList<>(texts.length);
        for (String text : texts) {
            items.add(new Item(text, I18nString.literal(text)));
        }
        ListView<Item> list = new ListView<>(item -> new Cell(item.text()));
        list.setItems(items);
        list.setItemName(Item::name);
        return list;
    }

    /** A row that paints a string and says nothing about itself; the list names it. */
    private static final class Cell extends Widget<Cell> {
        private final String text;

        Cell(String text) {
            this.text = text;
        }

        @Override
        protected Size onMeasure(Constraints constraints) {
            return constraints.constrain(constraints.maxWidth(), 28);
        }

        @Override
        protected void onPaint(Canvas canvas) {
            Theme theme = Theme.current();
            canvas.drawText(text, 12, height() / 2 + 5, theme.body(), theme.text());
        }
    }

    // ------------------------------------------------------------------------------ the window

    /**
     * Opens the gallery in a real window: the entries down the left in a list, the chosen one on
     * the right. For pointing a screen reader at one entry on a guest, and nothing more.
     *
     * <p>Run from the demo's runtime classpath — {@code ./gradlew :limn-demo:accessibilityGallery},
     * or {@code java -cp limn-demo-all.jar limn.demo.a11y.AccessibilityGallery} on a machine
     * holding the release jar; on macOS the JVM needs {@code -XstartOnFirstThread}, as the demo
     * does. An entry's name as the one argument opens the window on that entry.
     *
     * @param args optionally the name of the entry to open on
     */
    public static void main(String[] args) {
        List<Entry> entries = entries();
        int initial = 0;
        if (args.length > 0) {
            initial = entries.indexOf(entry(String.join(" ", args)));
        }
        // A gallery shows a menu bar as a subject, in its window, on every system.
        System.setProperty("limn.macos.systemMenuBar", "false");
        try (Backend backend = new LwjglBackend()) {
            NativeWindow window = backend.createWindow(
                    WindowConfig.of("Limn accessibility gallery", WIDTH, HEIGHT));

            Column holder = new Column();
            holder.crossAlignment(Flex.CrossAlignment.STRETCH);
            // Shown, not identified: an entry a reader run drives is listed in the run's language
            // (decision 68), so a reader pointed at this window reads the list in the language it
            // will hear the entry in; every other entry is listed by its own English name.
            ListView<Item> picker = rows(
                    entries.stream().map(entry -> entry.label().get()).toArray(String[]::new));
            picker.setAccessibleName("Entries");
            Row root = new Row();
            root.crossAlignment(Flex.CrossAlignment.STRETCH);
            root.add(SizedBox.ofWidth(PICKER_WIDTH, picker));
            root.add(Expanded.of(new ScrollView(pad(holder)), 1));

            Scene scene = new Scene(root);
            picker.onSelect(() -> show(holder, entries.get(picker.selectedIndex())));
            picker.setSelectedIndex(initial);
            scene.bind(window);
            window.show();
            backend.runEventLoop();
        }
    }

    /** Replaces what the holder shows with a fresh build of {@code entry}, and opens it. */
    private static void show(Column holder, Entry entry) {
        for (Widget<?> old : List.copyOf(holder.children())) {
            holder.remove(old);
        }
        Built built = entry.build();
        holder.add(built.root());
        // One frame later, so the entry has a box to anchor a popup or a dialog to.
        Ui.postDelayed(built.afterFirstFrame(), 100);
    }
}
