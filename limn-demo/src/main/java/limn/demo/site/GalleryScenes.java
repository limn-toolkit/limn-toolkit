package limn.demo.site;

import limn.components.Accelerator;
import limn.components.Breadcrumbs;
import limn.components.Button;
import limn.components.Tone;
import limn.components.Checkbox;
import limn.components.ComboBox;
import limn.components.SelectionMode;
import limn.components.Label;
import limn.components.PasswordField;
import limn.components.ProgressBar;
import limn.components.RadioButton;
import limn.components.SearchField;
import limn.components.SegmentedControl;
import limn.components.RangeSlider;
import limn.components.Card;
import limn.components.Expander;
import limn.components.ExpanderGroup;
import limn.components.Slider;
import limn.components.Spinner;
import limn.components.TabbedPane;
import limn.components.Theme;
import limn.components.TextArea;
import limn.components.TextField;
import limn.components.BackdropPanel;
import limn.components.ColorPicker;
import limn.components.ColorPickerButton;
import limn.components.ContextMenus;
import limn.components.Dialog;
import limn.components.DisplayMode;
import limn.components.Field;
import limn.components.ImageView;
import limn.components.ListView;
import limn.components.MediaControls;
import limn.components.Menu;
import limn.components.MenuBar;
import limn.components.MenuItem;
import limn.components.ScrollBar;
import limn.components.ScrollView;
import limn.components.Separator;
import limn.components.SelectionBar;
import limn.components.SplitPane;
import limn.components.ToolBar;
import limn.components.Validation;
import limn.components.VideoView;
import limn.components.Viewport3D;
import limn.components.chart.BarChart;
import limn.components.date.CalendarView;
import limn.components.date.DateField;
import limn.components.date.DatePicker;
import limn.components.date.DateRange;
import limn.components.chart.ChartSeries;
import limn.components.chart.DonutChart;
import limn.components.chart.LineChart;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Currency;

import limn.graphics.Color;
import limn.graphics.Font;
import limn.graphics.ParagraphStyle;
import limn.graphics.StyledText;
import limn.graphics.TextStyle;
import limn.input.Keys;
import limn.math.Quat;
import limn.math.Transform3D;
import limn.math.Vec3;
import limn.math.Vec4;
import limn.render3d.ColorSpace;
import limn.render3d.Graphics3D;
import limn.render3d.GpuTexture;
import limn.render3d.Light;
import limn.render3d.Material;
import limn.render3d.MeshData;
import limn.render3d.OrbitController;
import limn.render3d.Primitives;
import limn.render3d.Sampler;
import limn.render3d.TextureData;
import limn.render3d.scene.LightNode;
import limn.render3d.scene.MeshNode;
import limn.render3d.scene.Scene3D;
import limn.demo.BundledClip;
import limn.print.Document;
import limn.print.Paper;
import limn.print.PrintPreview;
import limn.video.Videos;
import limn.video.decode.SyntheticPattern;
import limn.video.decode.SyntheticSpec;
import limn.video.decode.SyntheticVideoDecoder;
import limn.video.ffmpeg.FfmpegVideoDecoder;
import limn.scene.Scene;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.Flex;
import limn.scene.layout.Padding;
import limn.scene.layout.Row;
import limn.scene.layout.SizedBox;
import limn.scene.layout.Stack;

import java.util.List;

/**
 * One scene per documented component, each containing <em>only</em> that component.
 *
 * <p>These are not the showcase and they are not crops of it. A reference screen shows
 * a component surrounded by twenty others and at whatever size the surrounding layout left
 * it; a documentation page has to show the component itself, at its own size, in the states
 * worth naming. So the gallery captures these, and the showcase stays what it is: a
 * place to try the toolkit, not the source of its documentation.
 *
 * <p><b>Every scene is inside a {@code #region} marker, and the site extracts the marked
 * text as that entry's code sample.</b> The picture and the snippet therefore come from the
 * same lines: a sample on the site is a sample {@code ./gradlew check} compiles, and there
 * is no third place where either could be edited on its own. The build fails if a region a
 * manifest entry names is missing, so deleting one is caught rather than shipped as an
 * empty code block.
 *
 * <p>Scenes must be <b>deterministic</b>: no clock in frame, no animation left mid-flight,
 * no value that depends on the machine. Two runs of the same entry produce the same pixels.
 */
final class GalleryScenes {

    private GalleryScenes() {
    }

    /**
     * A built scene. It carries no size: every entry is captured on ONE fixed canvas.
     *
     * <p>Per-entry sizes were tried first and are the reason this note exists. Resizing the
     * window between shots races the framebuffer; the resize lands asynchronously, so a
     * scene built too early lays out against the previous entry's size and the capture
     * returns the leftover pixels of the shot before it, flipped, down one edge. A fixed
     * canvas removes the race rather than timing it, and it also gives the gallery grid
     * uniform cards, which is what keeps that page free of layout shift.
     */
    /**
     * @param pointer the arrow layer sitting over the content. Every scene carries one and
     *                it draws nothing until the gallery's film loop moves it, so a still
     *                capture is the same picture it was before animation existed.
     * @param content the widget this entry is about. The capture reports its box so the site
     *                can crop a film to it: trimming the pixels instead works for a picture
     *                and fails for a film, because a component that is mostly background
     *                (a split pane is two labels and a hairline) trims to its ink, and
     *                anything that then MOVES moves outside the crop.
     */
    record Built(Scene scene, PointerLayer pointer, Widget<?> content, FrameClock clock) {
    }

    /**
     * Every entry the gallery renders. Adding a component here adds it to the site: the
     * page is built from the manifest this produces, so no list is maintained twice.
     *
     * <p><b>This order is the order of the component page</b>, which reads it as written and
     * does not sort. It runs from what nearly every window needs down to what one window in
     * a hundred does, so that a reader meeting the toolkit sees the vocabulary they will
     * actually type first, and the specialised surfaces (charts, the colour picker, glass,
     * video, 3D) after it. Alphabetical would open the page on BackdropPanel, which is the
     * component least likely to be anyone's first question.
     *
     * <p>So adding an entry means deciding where it belongs, and appending is a decision
     * too. The pairs deliberately kept together rather than ranked are ProgressBar and its
     * indeterminate variant, and ComboBox and the same combo holding many: one component, two
     * pictures. ColorPicker and the button that opens one in a dialog are kept together too, as
     * the two answers to one question: how much of the window a colour may take.
     */
    static List<GalleryEntry> entries() {
        return List.of(
                // The vocabulary of an ordinary window.
                new GalleryEntry("button", "Button", "gallery:button", GalleryScenes::button),
                new GalleryEntry("label", "Label", "gallery:label", GalleryScenes::label),
                new GalleryEntry("styled-text", "Styled text", "gallery:styled-text",
                        GalleryScenes::styledText),
                new GalleryEntry("text-field", "TextField", "gallery:text-field",
                        GalleryScenes::textField),
                new GalleryEntry("field", "Field", "gallery:field", GalleryScenes::field),
                new GalleryEntry("checkbox", "Checkbox and switch", "gallery:checkbox",
                        GalleryScenes::checkbox),
                new GalleryEntry("combo-box", "ComboBox", "gallery:combo-box",
                        GalleryScenes::comboBox),
                new GalleryEntry("combo-box-many", "ComboBox (many)", "gallery:combo-box-many",
                        GalleryScenes::comboBoxMany),
                new GalleryEntry("list-view", "ListView", "gallery:list-view",
                        GalleryScenes::listView),
                new GalleryEntry("table", "Table", "gallery:table", GalleryScenes::table),
                new GalleryEntry("tree", "Tree", "gallery:tree", GalleryScenes::tree),
                new GalleryEntry("scroll-view", "ScrollView and ScrollBar",
                        "gallery:scroll-view", GalleryScenes::scrollView),
                new GalleryEntry("dialog", "Dialog", "gallery:dialog", GalleryScenes::dialog),
                new GalleryEntry("menu-bar", "MenuBar", "gallery:menu-bar",
                        GalleryScenes::menuBar),
                new GalleryEntry("popup-menu", "PopupMenu and ContextMenus", "gallery:popup-menu",
                        GalleryScenes::popupMenu),
                new GalleryEntry("tool-bar", "ToolBar", "gallery:tool-bar",
                        GalleryScenes::toolBar),
                new GalleryEntry("selection-bar", "SelectionBar", "gallery:selection-bar",
                        GalleryScenes::selectionBar),
                new GalleryEntry("breadcrumbs", "Breadcrumbs", "gallery:breadcrumbs",
                        GalleryScenes::breadcrumbs),

                // Reached for on most screens, but not on every one.
                new GalleryEntry("tabbed-pane", "TabbedPane", "gallery:tabbed-pane",
                        GalleryScenes::tabbedPane),
                new GalleryEntry("text-area", "TextArea", "gallery:text-area",
                        GalleryScenes::textArea),
                new GalleryEntry("radio-button", "RadioButton", "gallery:radio-button",
                        GalleryScenes::radioButton),
                new GalleryEntry("separator", "Separator", "gallery:separator",
                        GalleryScenes::separator),
                new GalleryEntry("progress-bar", "ProgressBar", "gallery:progress-bar",
                        GalleryScenes::progressBar),
                new GalleryEntry("progress-indeterminate", "ProgressBar (indeterminate)",
                        "gallery:progress-indeterminate", GalleryScenes::progressIndeterminate),
                new GalleryEntry("image-view", "ImageView", "gallery:image-view",
                        GalleryScenes::imageView),
                new GalleryEntry("search-field", "SearchField", "gallery:search-field",
                        GalleryScenes::searchField),
                new GalleryEntry("password-field", "PasswordField", "gallery:password-field",
                        GalleryScenes::passwordField),

                // A particular job, on a particular screen.
                new GalleryEntry("slider", "Slider", "gallery:slider", GalleryScenes::slider),
                new GalleryEntry("range-slider", "RangeSlider", "gallery:range-slider",
                        GalleryScenes::rangeSlider),
                new GalleryEntry("expander", "Expander", "gallery:expander",
                        GalleryScenes::expander),
                new GalleryEntry("card", "Card", "gallery:card", GalleryScenes::card),
                new GalleryEntry("badge", "Badge", "gallery:badge", GalleryScenes::badge),
                new GalleryEntry("avatar", "Avatar and AvatarGroup", "gallery:avatar",
                        GalleryScenes::avatar),
                new GalleryEntry("popover", "Popover", "gallery:popover", GalleryScenes::popover),
                new GalleryEntry("spinner", "Spinner", "gallery:spinner", GalleryScenes::spinner),
                new GalleryEntry("date-field", "DateField", "gallery:date-field",
                        GalleryScenes::dateField),
                new GalleryEntry("date-picker", "DatePicker", "gallery:date-picker",
                        GalleryScenes::datePicker),
                new GalleryEntry("calendar-view", "CalendarView", "gallery:calendar-view",
                        GalleryScenes::calendarView),
                new GalleryEntry("split-pane", "SplitPane", "gallery:split-pane",
                        GalleryScenes::splitPane),
                new GalleryEntry("segmented-control", "SegmentedControl",
                        "gallery:segmented-control", GalleryScenes::segmentedControl),
                new GalleryEntry("bar-chart", "BarChart", "gallery:bar-chart",
                        GalleryScenes::barChart),
                new GalleryEntry("line-chart", "LineChart", "gallery:line-chart",
                        GalleryScenes::lineChart),
                new GalleryEntry("donut-chart", "DonutChart", "gallery:donut-chart",
                        GalleryScenes::donutChart),

                // The specialised surfaces: an application asks for these by name.
                new GalleryEntry("print-preview", "PrintPreview", "gallery:print-preview",
                        GalleryScenes::printPreview),
                new GalleryEntry("color-picker", "ColorPicker", "gallery:color-picker",
                        GalleryScenes::colorPicker),
                new GalleryEntry("color-picker-button", "ColorPickerButton",
                        "gallery:color-picker-button", GalleryScenes::colorPickerButton),
                new GalleryEntry("surface", "Surface", "gallery:surface",
                        GalleryScenes::surface),
                new GalleryEntry("backdrop-panel", "BackdropPanel", "gallery:backdrop-panel",
                        GalleryScenes::backdropPanel),
                new GalleryEntry("video-view", "VideoView", "gallery:video-view",
                        GalleryScenes::videoView),
                new GalleryEntry("media-controls", "MediaControls", "gallery:media-controls",
                        GalleryScenes::mediaControls),
                new GalleryEntry("viewport-3d", "Viewport3D", "gallery:viewport-3d",
                        GalleryScenes::viewport3d));
    }

    // ---------------------------------------------------------------- scenes

    // #region gallery:button
    static Built button() {
        Row row = new Row();
        row.gap(12).crossAlignment(Flex.CrossAlignment.CENTER);
        Button disabled = new Button("Disabled");
        disabled.setEnabled(false);
        row.add(new Button("Primary"));
        row.add(new Button("Secondary").setStyle(Button.Style.SECONDARY));
        row.add(new Button("Tertiary").setStyle(Button.Style.TERTIARY));
        row.add(new Button("Delete").setStyle(Button.Style.SECONDARY).setDestructive(true));
        row.add(disabled);
        return scene(row);
    }
    // #endregion

    // #region gallery:checkbox
    static Built checkbox() {
        Column column = new Column();
        column.gap(12);
        column.add(new Checkbox(Checkbox.Variant.BOX, "Box, checked").setChecked(true));
        column.add(new Checkbox(Checkbox.Variant.BOX, "Box, unchecked"));
        column.add(new Checkbox(Checkbox.Variant.SWITCH, "Switch, on").setChecked(true));
        column.add(new Checkbox(Checkbox.Variant.SWITCH, "Switch, off"));
        return scene(column);
    }
    // #endregion

    // #region gallery:radio-button
    static Built radioButton() {
        RadioButton one = new RadioButton("Selected");
        RadioButton two = new RadioButton("Not selected");
        new limn.components.ButtonGroup().add(one).add(two);
        one.select();
        Column column = new Column();
        column.gap(12);
        column.add(one);
        column.add(two);
        return scene(column);
    }
    // #endregion

    // #region gallery:text-field
    static Built textField() {
        Column column = new Column();
        column.gap(12);
        column.add(new TextField().setText("Typed text"));
        column.add(new TextField().setPlaceholder("Placeholder"));
        // A mask writes its own literals: what is typed is KLM4217, what shows is KLM-4217.
        column.add(new TextField().setPlaceholder("Serial number").setMask("AAA-0000")
                .setText("KLM4217"));
        return scene(column);
    }
    // #endregion

    // #region gallery:password-field
    static Built passwordField() {
        // The dot is DRAWN rather than typeset, so it needs no glyph coverage at any
        // control size, which is why this reads the same in every locale on the site.
        PasswordField masked = new PasswordField();
        masked.setText("correct horse");
        return scene(masked);
    }
    // #endregion

    // #region gallery:field
    static Built field() {
        // The caption names the control, to a screen reader too. The line under it is the helper
        // text until the application decides a state, and then the message, after the state's
        // glyph, so the state never rests on colour alone.
        Field email = new Field("Email", new TextField().setText("ana.lima@"))
                .setRequired(true)
                .setValidation(Validation.ERROR, "Enter an address like ana@example.com");
        Field phone = new Field("Phone", new TextField().setPlaceholder("+55 11 91234-5678"))
                .setHelperText("Only if a delivery goes wrong");
        Field user = new Field("Username", new TextField().setText("ana.lima"))
                .setValidation(Validation.SUCCESS, "Available");
        Column form = new Column();
        form.gap(12).crossAlignment(Flex.CrossAlignment.STRETCH);
        form.add(email);
        form.add(phone);
        form.add(user);
        return scene(new SizedBox(300, SizedBox.UNSET, form));
    }
    // #endregion

    // #region gallery:text-area
    static Built textArea() {
        TextArea area = new TextArea();
        area.setText("""
                A multiline editor with draggable scrollbars.
                Arrow keys move across lines; the wheel scrolls.
                Selection is by grapheme cluster, so combining
                marks and ZWJ emoji are never split.""");
        return scene(new SizedBox(360, 120, area));
    }
    // #endregion

    // #region gallery:search-field
    static Built searchField() {
        return scene(new SearchField());
    }
    // #endregion

    // #region gallery:combo-box
    static Built comboBox() {
        // Editable: typing narrows the list, the items that start with the text first, and a
        // click or Enter picks one. Without setEditable(true) the field is a button.
        ComboBox<String> combo = new ComboBox<>(List.of("Alps", "Andes", "Appalachians", "Atlas",
                "Carpathians", "Caucasus", "Himalayas", "Pyrenees", "Rockies", "Urals"))
                .setEditable(true);
        combo.setSelectedItem("Andes");
        // A height, and the list is what it is for: this entry is filmed opening its list, and
        // the site crops the still and the film of an entry to ONE box, so that pressing play
        // swaps a picture rather than resizing the card. That box is the widget's, measured
        // while the layout settles -- before any list exists. Cropped to the field alone, the
        // film published a drop-down with its head cut off.
        Column room = new Column();
        room.mainAlignment(Flex.MainAlignment.START).crossAlignment(Flex.CrossAlignment.STRETCH);
        room.add(combo);
        return scene(new SizedBox(260, 176, room));
    }
    // #endregion

    // #region gallery:combo-box-many
    static Built comboBoxMany() {
        // Holding many: a chip per item in the list's order, and a count of what does not fit.
        ComboBox<String> combo = new ComboBox<>(List.of("Alps", "Andes", "Appalachians", "Atlas",
                "Carpathians", "Caucasus", "Himalayas", "Pyrenees", "Rockies", "Urals"))
                .setSelectionMode(SelectionMode.MULTI);
        combo.setSelectedItems(List.of("Andes", "Atlas", "Caucasus", "Himalayas", "Pyrenees", "Urals"));
        return scene(new SizedBox(300, SizedBox.UNSET, combo));
    }
    // #endregion

    // #region gallery:slider
    static Built slider() {
        Slider slider = new Slider(0, 100);
        slider.setValue(65);
        return scene(new SizedBox(280, SizedBox.UNSET, slider));
    }
    // #endregion

    // #region gallery:range-slider
    static Built rangeSlider() {
        // Two thumbs that never cross: the lower stops at the upper, and the other way round.
        RangeSlider price = new RangeSlider(0, 500);
        price.setStep(10);
        price.setValues(120, 340);
        return scene(new SizedBox(280, SizedBox.UNSET, price));
    }
    // #endregion

    // #region gallery:expander
    static Built expander() {
        // A group keeps one section open; the summary says what a closed one holds.
        ExpanderGroup group = new ExpanderGroup();
        Column sections = new Column();
        Label shipping = new Label("Delivered in three to five working days.");
        for (Expander section : List.of(
                new Expander("Shipping", shipping).setSummary("Free"),
                new Expander("Returns", new Label("Within thirty days, unused.")).setSummary("30 days"),
                new Expander("Warranty", new Label("Two years against defects.")).setSummary("2 years"))) {
            group.add(section);
            sections.add(section);
        }
        group.setExpandedIndex(0);
        return scene(new SizedBox(320, SizedBox.UNSET, sections));
    }
    // #endregion

    // #region gallery:badge
    static Built badge() {
        // A status in each tone, a count past what it shows, and a dot beside a name.
        Row tones = new Row();
        tones.gap(8).crossAlignment(Flex.CrossAlignment.CENTER);
        tones.add(new limn.components.Badge("Open").setTone(limn.components.Tone.INFO));
        tones.add(new limn.components.Badge("Paid").setTone(limn.components.Tone.SUCCESS));
        tones.add(new limn.components.Badge("Due soon").setTone(limn.components.Tone.WARNING));
        tones.add(new limn.components.Badge("Overdue").setTone(limn.components.Tone.DANGER));
        Row counts = new Row();
        counts.gap(8).crossAlignment(Flex.CrossAlignment.CENTER);
        counts.add(new Label("Inbox"));
        counts.add(limn.components.Badge.ofCount(3).setTone(limn.components.Tone.ACCENT));
        counts.add(new Label("Alerts"));
        counts.add(limn.components.Badge.ofCount(128).setTone(limn.components.Tone.DANGER));
        counts.add(new Label("Ana Lima"));
        counts.add(limn.components.Badge.dot(limn.i18n.I18nString.literal("Unread"))
                .setTone(limn.components.Tone.ACCENT));
        Column column = new Column();
        column.gap(12);
        column.add(tones);
        column.add(counts);
        return scene(column);
    }
    // #endregion

    // #region gallery:avatar
    static Built avatar() {
        // People as initials over a colour of their own, and approvers past the four drawn.
        Row people = new Row();
        people.gap(10).crossAlignment(Flex.CrossAlignment.CENTER);
        for (String name : List.of("Ana Lima", "Rui Costa", "Mei Chen")) {
            people.add(new limn.components.Avatar(name));
        }
        limn.components.AvatarGroup approvers = new limn.components.AvatarGroup();
        for (String name : List.of("Ana Lima", "Rui Costa", "Mei Chen", "Omar Haddad",
                "Lena Vogel", "Kofi Mensah")) {
            approvers.add(new limn.components.Avatar(name));
        }
        approvers.setAccessibleName("Approvers");
        people.add(new SizedBox(16, 1));
        people.add(approvers);
        return scene(people);
    }
    // #endregion

    // #region gallery:popover
    static Built popover() {
        // IN_SCENE, as the dialog's: a popover in a window of its own is not in this window's
        // picture. The box leaves room under the button for the panel it opens.
        Button filter = new Button("Filter").setStyle(Button.Style.SECONDARY);
        Column panel = new Column();
        panel.gap(10);
        panel.add(new limn.components.Field("Customer contains", new TextField().setText("Kestrel")));
        panel.add(new Checkbox(Checkbox.Variant.BOX, "Overdue only"));
        limn.components.Popover popover = new limn.components.Popover(panel)
                .setDisplayMode(DisplayMode.IN_SCENE).setAccessibleName("Filter orders")
                .attachTo(filter);
        Column owner = new Column();
        owner.add(filter);
        Built built = scene(new SizedBox(300, 220, owner));
        popover.showFor(filter);
        return built;
    }
    // #endregion

    // #region gallery:card
    static Built card() {
        // A customer's record, and an invoice clicked anywhere above the actions under it.
        Card customer = new Card(new Label("Office furniture, delivered every Monday.").setWrap(true))
                .setTitle("Harbor Lane Supplies")
                .setSubtitle("Customer since 2019")
                .setHeaderSuffix(new Label("$48,200").setStrong(true));
        Card invoice = new Card(new Label("Three items, due on Friday.").setWrap(true))
                .setTitle("Invoice 1042")
                .setSubtitle("Harbor Lane Supplies")
                .setFooter(new Button("Hold").setStyle(Button.Style.SECONDARY), new Button("Approve"));
        invoice.onActivate(() -> { }); // a click above the footer opens the invoice
        Column cards = new Column();
        cards.gap(12).crossAlignment(Flex.CrossAlignment.STRETCH);
        cards.add(customer);
        cards.add(invoice);
        return scene(new SizedBox(340, SizedBox.UNSET, cards));
    }
    // #endregion

    // #region gallery:spinner
    static Built spinner() {
        Spinner spinner = new Spinner(0, 100, 1);
        spinner.setValue(42);
        return scene(spinner);
    }
    // #endregion

    // #region gallery:date-field
    static Built dateField() {
        // The segments, their order and the separators are the language's own: this same code
        // reads day/month/year in Portuguese and month/day/year in American English.
        DateField field = new DateField();
        field.setDate(LocalDate.of(2026, 9, 9));
        return scene(field);
    }
    // #endregion

    // #region gallery:date-picker
    static Built datePicker() {
        DatePicker picker = new DatePicker();
        picker.setDate(LocalDate.of(2026, 9, 9));
        picker.setMinDate(LocalDate.of(2026, 1, 1));
        // Room for the calendar, for the combo box's reason above: this entry is filmed
        // opening it in the scene, and the site crops the still and the film to the one box
        // measured before any calendar exists. The card measured 248 by 268 points, opened
        // under the field's 32; as wide as the card, the field and the card share their edges.
        Column room = new Column();
        room.mainAlignment(Flex.MainAlignment.START).crossAlignment(Flex.CrossAlignment.STRETCH);
        room.add(picker);
        return scene(new SizedBox(248, 308, room));
    }
    // #endregion

    // #region gallery:calendar-view
    static Built calendarView() {
        CalendarView calendar = new CalendarView();
        calendar.setVisibleMonth(LocalDate.of(2026, 9, 9));
        calendar.setSelectionMode(CalendarView.SelectionMode.RANGE);
        calendar.setSelectedRange(new DateRange(LocalDate.of(2026, 9, 14),
                LocalDate.of(2026, 9, 25)));
        calendar.setShowWeekNumbers(true);
        calendar.setDateFilter(day -> day.getDayOfWeek() != DayOfWeek.SATURDAY
                && day.getDayOfWeek() != DayOfWeek.SUNDAY);
        return scene(calendar);
    }
    // #endregion

    // #region gallery:progress-bar
    static Built progressBar() {
        Column column = new Column();
        column.gap(16);
        // Determinate only: an indeterminate bar animates, and an animated widget captured
        // mid-sweep gives a different picture every run.
        column.add(new Label("Determinate").setMuted(true));
        column.add(new ProgressBar().setProgress(0.62f).setPreferredWidth(280));
        return scene(column);
    }
    // #endregion

    // #region gallery:segmented-control
    static Built segmentedControl() {
        SegmentedControl control = new SegmentedControl(List.of("Day", "Week", "Month"));
        control.setSelectedIndex(1);
        return scene(control);
    }
    // #endregion

    // #region gallery:tabbed-pane
    static Built tabbedPane() {
        // Closable: the selected tab and the one under the pointer show their close button, and
        // every tab is dragged along the bar to a new place.
        TabbedPane tabs = new TabbedPane().setTabsClosable(true);
        tabs.addTab("Overview", new Label("Content of the selected tab."));
        tabs.addTab("Details", new Label("Second tab."));
        tabs.addTab("History", new Label("Third tab."));
        return scene(new SizedBox(360, 120, tabs));
    }
    // #endregion

    // #region gallery:video-view
    static Built videoView() {
        // The PURE-JAVA source, deliberately: the toolkit's synthetic generator needs no
        // native, no third-party codec and no media file, so this renders identically on
        // any machine and on a CI runner that has never built FFmpeg. The still therefore
        // shows the WIDGET working, not a codec; the caption on the site says so, because
        // a frame of H.264 is not what this picture is evidence of.
        SyntheticSpec spec = SyntheticSpec.of(400, 226)
                .withPattern(SyntheticPattern.BARS)
                .withFrameCount(1);
        // FILL, and a box the size of the frame: the default CONTAIN letterboxes inside its
        // box whenever the two aspects differ at all, and a transport aligned to the box then
        // hangs over the edge of the picture it is supposed to be sitting on.
        VideoView view = new VideoView(SyntheticVideoDecoder.open(spec));
        view.setFit(VideoView.Fit.FILL).setPreferredSize(400, 226);

        // The transport is NOT part of the widget: it is ordinary controls under the picture.
        // CENTER rather than STRETCH, and a transport narrower than the frame: a video view
        // sizes itself from the stream it is showing, so the two widths are never a number
        // this file gets to pick, and centring is what stays right when they differ.
        Column player = new Column();
        player.gap(4).crossAlignment(Flex.CrossAlignment.CENTER);
        player.add(view);
        player.add(new SizedBox(320, SizedBox.UNSET, transport()));
        return scene(player);
    }

    /**
     * A play/scrub/volume bar for the picture above it: a Button, two Sliders and a Label,
     * and nothing the video widget itself provides. One size step down is what keeps a
     * transport reading as chrome rather than as content.
     */
    private static Widget<?> transport() {
        Slider scrub = new Slider(0, 100);
        scrub.setValue(38);
        Slider volume = new Slider(0, 100);
        volume.setValue(70);

        Row row = new Row();
        row.gap(8).crossAlignment(Flex.CrossAlignment.CENTER);
        row.add(new Button("Pause").setStyle(Button.Style.SECONDARY));
        row.add(limn.scene.layout.Expanded.of(scrub));
        row.add(new Label("0:24 / 1:03").setMuted(true));
        row.add(new SizedBox(52, SizedBox.UNSET, volume));

        Padding bar = new Padding(limn.scene.Insets.symmetric(10, 2), row);
        bar.setControlSize(limn.scene.ControlSize.SMALL);
        return bar;
    }
    // #endregion

    // #region gallery:media-controls
    static Built mediaControls() {
        // Real H.264 here, where the entry above is deliberately synthetic. A transport is a
        // control over a film: a scrub that lands somewhere is the claim this picture makes, and
        // colour bars that look the same at every position cannot carry it. The clip is the
        // ten-second Big Buck Bunny excerpt the build already copies into this jar for the demo's
        // video screen (ADR 027) -- (c) 2008 Blender Foundation, CC BY 3.0, credited under the
        // pictures on the page that publishes them.
        Videos.installDecoder(new FfmpegVideoDecoder());
        String missing = FfmpegVideoDecoder.unavailableReason();
        if (missing != null) {
            // Loudly, and before anything is drawn: a capture that publishes a black rectangle
            // satisfies the manifest and tells the reader the widget is broken.
            throw new IllegalStateException("the MediaControls entry films real H.264 and the "
                    + "FFmpeg decoder will not load: " + missing);
        }
        VideoView view = new VideoView(Videos.open(BundledClip.path()));
        // Smaller than the video view's own entry, and the reason is the film rather than the
        // layout: every frame of moving footage is a photograph the published animation has to
        // carry, and at 400 points wide this one came to 1.5 MB against the 400 kB a component
        // film is allowed (build-gallery.mjs). The bar is the widget on show; the picture only
        // has to be big enough to see the scrub land in it.
        view.setFit(VideoView.Fit.FILL).setPreferredSize(320, 180);

        // The bar is as wide as the picture it drives: a transport narrower than its film reads
        // as a control that belongs to something else.
        Column player = new Column();
        player.gap(6).crossAlignment(Flex.CrossAlignment.CENTER);
        player.add(view);
        player.add(new SizedBox(320, SizedBox.UNSET, new MediaControls(view)));
        return scene(player);
    }
    // #endregion

    // #region gallery:label
    static Built label() {
        Column column = new Column();
        column.gap(10);
        column.add(new Label("Body text"));
        column.add(new Label("Muted text").setMuted(true));
        Label clipped = new Label("A long line that does not fit, measured and ellipsised");
        clipped.setOverflow(Label.Overflow.ELLIPSIS);
        column.add(new SizedBox(260, SizedBox.UNSET, clipped));
        return scene(column);
    }
    // #endregion

    // #region gallery:styled-text
    static Built styledText() {
        TextStyle figure = TextStyle.of().weight(600);
        StyledText notice = StyledText.builder()
                .paragraph(ParagraphStyle.of().text(TextStyle.of().weight(600).scale(1.15f)).space(0, 6))
                .append("Invoice 4512")
                .paragraph(ParagraphStyle.of().space(0, 6))
                .append("Total ").append("R$\u00A01.234,00", figure)
                .append(", due ").append("tomorrow", TextStyle.of().ink(Tone.WARNING))
                .append(". Paid in part: ").append("R$\u00A01.500,00", TextStyle.of().strikethrough())
                .append(" ").append("R$\u00A01.234,00", TextStyle.of().ink(Tone.SUCCESS)).append(".")
                .paragraph(ParagraphStyle.of().list(ParagraphStyle.ListMarker.NUMBER))
                .append("Check the ").append("tax number", TextStyle.of().underline(TextStyle.Underline.WAVY,
                        Tone.DANGER)).append(" before sending.")
                .paragraph(ParagraphStyle.of().list(ParagraphStyle.ListMarker.NUMBER))
                .append("Area: 12 m").append("2", TextStyle.of().superscript())
                .append(", water H").append("2", TextStyle.of().subscript()).append("O.")
                .paragraph(ParagraphStyle.of().list(ParagraphStyle.ListMarker.BULLET, 1))
                .append("A ").append("highlighted", TextStyle.of().background(() -> Theme.current().primary())
                        .ink(() -> Theme.current().onPrimary())).append(" note, ").append("italic", TextStyle.of().italic())
                .append(" and ").append("light", TextStyle.of().weight(300)).append(".")
                .paragraph(ParagraphStyle.of().list(ParagraphStyle.ListMarker.BULLET, 1))
                .append("Reference ").append("INV-4512-B", TextStyle.of().family(Font.MONOSPACE_FAMILY)
                        .background(() -> Theme.current().surfaceRaised()))
                .append(", in the monospace family.")
                .build();
        Label label = new Label("").setText(notice).setWrap(true);
        return scene(new SizedBox(340, SizedBox.UNSET, label));
    }
    // #endregion

    // #region gallery:separator
    static Built separator() {
        Column column = new Column();
        column.gap(14);
        column.add(new Label("Above"));
        column.add(new SizedBox(260, SizedBox.UNSET, Separator.horizontal()));
        column.add(new Label("Below").setMuted(true));
        return scene(column);
    }
    // #endregion

    // #region gallery:tool-bar
    static Built toolBar() {
        ToolBar bar = new ToolBar();
        bar.addItem(new Button("New"));
        bar.addItem(new Button("Open").setStyle(Button.Style.SECONDARY));
        bar.addSeparator();
        bar.addItem(new Button("Save").setStyle(Button.Style.SECONDARY));
        // With less room than its items need, the ones that do not fit go into a menu.
        ToolBar narrow = new ToolBar();
        for (String name : List.of("New", "Open", "Save", "Print")) {
            narrow.addItem(new Button(name).setStyle(Button.Style.SECONDARY));
        }
        Column column = new Column();
        column.gap(16);
        column.add(bar);
        column.add(new SizedBox(210, SizedBox.UNSET, narrow));
        return scene(column);
    }
    // #endregion

    // #region gallery:selection-bar
    static Built selectionBar() {
        ListView<String> files = new ListView<>(
                name -> new Padding(limn.scene.Insets.symmetric(8, 12), new Label(name)));
        files.setItems(List.of("Contract.pdf", "Invoice 1042.pdf", "Logo.svg", "Notes.txt"));
        files.setSelectionMode(SelectionMode.MULTI);
        files.setSelectedIndex(1);
        // Shown while rows are selected, above them; what does not fit goes into its "More" menu.
        SelectionBar bar = new SelectionBar(files);
        bar.addAction(new Button("Share").setStyle(Button.Style.TERTIARY));
        bar.addAction(new Button("Delete").setStyle(Button.Style.TERTIARY).setDestructive(true));
        Column column = new Column();
        column.gap(8).crossAlignment(Flex.CrossAlignment.STRETCH);
        column.add(bar);
        column.add(new SizedBox(SizedBox.UNSET, 150, files));
        return scene(new SizedBox(420, SizedBox.UNSET, column));
    }
    // #endregion

    // #region gallery:breadcrumbs
    static Built breadcrumbs() {
        List<String> path = List.of("Clients", "ACME", "Orders", "Order 1042");
        Breadcrumbs<String> whole = new Breadcrumbs<String>().setPath(path);
        // The same path with less room: its middle levels are in the "…" menu.
        Breadcrumbs<String> narrow = new Breadcrumbs<String>().setPath(path);
        Column column = new Column();
        column.gap(16);
        column.add(whole);
        column.add(new SizedBox(250, SizedBox.UNSET, narrow));
        return scene(column);
    }
    // #endregion

    // #region gallery:menu-bar
    static Built menuBar() {
        // The bar itself is drawn IN the scene, so it captures with the window. Its
        // dropdowns are native windows and are a separate entry.
        Menu file = new Menu();
        file.add(MenuItem.of("New", () -> { }));
        file.add(MenuItem.of("Open…", () -> { }));
        file.add(MenuItem.separator());
        file.add(MenuItem.check("Word wrap", true, on -> { }));
        MenuBar bar = new MenuBar();
        bar.addMenu("File", file);
        bar.addMenu("Edit", new Menu());
        bar.addMenu("View", new Menu());
        return scene(new SizedBox(300, SizedBox.UNSET, bar));
    }
    // #endregion

    // #region gallery:popup-menu
    static Built popupMenu() {
        ListView<String> files = new ListView<>(
                name -> new Padding(limn.scene.Insets.symmetric(8, 12), new Label(name)));
        files.setItems(List.of("Contract.pdf", "Invoice 1042.pdf", "Logo.svg", "Notes.txt"));
        files.setSelectedIndex(1);
        // Wrapped, not set: the wrapper answers the right button, the Menu key and Shift+F10
        // alike, and asks for the menu at the moment of the gesture, so its rows can name what
        // is selected then. Each column is a window of its own and may leave this one.
        Widget<?> withMenu = ContextMenus.attach(files, () -> {
            Menu moveTo = new Menu();
            moveTo.addItem("Documents", () -> { });
            moveTo.addItem("Archive", () -> { });
            Menu menu = new Menu();
            menu.addItem("Open " + files.selectedItem(), () -> { });
            menu.add(MenuItem.of("Rename…", () -> { }).setAccelerator(Accelerator.of(Keys.F2)));
            menu.addSubmenu("Move to", moveTo);
            menu.addSeparator();
            menu.addItem("Delete", () -> { });
            return menu;
        });
        return scene(new SizedBox(320, 240, withMenu));
    }
    // #endregion

    // #region gallery:list-view
    static Built listView() {
        // Rows are materialised on demand: the list only ever builds what the viewport
        // shows, so this adapter would cost the same with a million rows.
        List<String> rows = new java.util.ArrayList<>(java.util.stream.IntStream.rangeClosed(1, 1000)
                .mapToObj(i -> "Row " + i).toList());
        ListView<String> list = new ListView<>(
                text -> new Padding(limn.scene.Insets.symmetric(8, 12), new Label(text)));
        list.setItems(rows);
        // Rows the user rearranges: dragged to another place, or moved with Alt+Shift+Up and
        // Down. The list shows the move and the handler makes it, in the application's own list.
        list.setDragEnabled(true);
        list.onReorder((moved, index) -> {
            rows.removeAll(moved);
            rows.addAll(index, moved);
        });
        return scene(new SizedBox(320, 130, list));
    }
    // #endregion

    // #region gallery:tree
    static Built tree() {
        // The application's own node. A class and not a record: a node is the same node after
        // its children change, which is what the tree keeps a branch open by.
        final class Node {
            final String name;
            final java.util.List<Node> kids;

            Node(String name, Node... kids) {
                this.name = name;
                this.kids = new java.util.ArrayList<>(List.of(kids));
            }

            boolean take(Node node) {
                return kids.remove(node) || kids.stream().anyMatch(kid -> kid.take(node));
            }
        }
        // The model answers three questions about the application's own objects: where the tree
        // starts, what is under a node, and what widget draws one. Nothing here is a node type
        // the toolkit owns.
        Node top = new Node("",
                new Node("Documents",
                        new Node("Reports", new Node("2026.pdf")),
                        new Node("notes.md")),
                new Node("Media", new Node("clip.mp4")),
                new Node("archive.zip"));
        limn.components.tree.Tree<Node> tree = new limn.components.tree.Tree<>(
                new limn.components.tree.Tree.Model<Node>() {
                    @Override
                    public java.util.List<Node> roots() {
                        return top.kids;
                    }

                    @Override
                    public java.util.List<Node> children(Node node) {
                        return node.kids;
                    }

                    @Override
                    public Widget<?> cellFor(Node node) {
                        // A row is whatever the application builds: the tree reserves the indent
                        // and the triangle, and hands the rest of the width to this. An icon
                        // before the text and a count against the trailing edge are composed
                        // here, not configured on the widget.
                        Label text = new Label(node.name);
                        text.setIcon(limn.graphics.SvgIcon.fromResource(node.kids.isEmpty()
                                ? "/limn/components/icons/info.svg"
                                : "/limn/components/icons/settings.svg"));
                        Row row = new Row();
                        row.gap(8).crossAlignment(Flex.CrossAlignment.CENTER);
                        row.add(limn.scene.layout.Expanded.of(text));
                        if (!node.kids.isEmpty()) {
                            row.add(new Label(String.valueOf(node.kids.size())).setMuted(true));
                        }
                        return new Padding(limn.scene.Insets.symmetric(6, 4), row);
                    }
                });
        // Nodes the user rearranges: dropped on a node they go into it, near its edge before
        // or after it, and Alt+Shift with an arrow moves the selected one. A null parent is the
        // top level.
        tree.setDragEnabled(true);
        tree.onReorder((nodes, parent, index) -> {
            nodes.forEach(top::take);
            (parent == null ? top : parent).kids.addAll(index, nodes);
        });
        Node documents = top.kids.get(0);
        tree.expand(documents);
        tree.setSelected(documents.kids.get(1));
        return scene(new SizedBox(300, 190, tree));
    }
    // #endregion

    // #region gallery:table
    static Built table() {
        // Columns say how a row becomes a cell; the rows are the application's own list, held
        // by reference and read only when they are on screen.
        record Release(String name, String platform, int downloads) {
        }
        List<Release> rows = List.of(
                new Release("Meridian", "Windows", 4820), new Release("Halcyon", "macOS", 3915),
                new Release("Corvid", "Linux", 2760), new Release("Lumen", "Windows", 2314),
                new Release("Tessera", "macOS", 1987), new Release("Orrery", "Linux", 1502),
                new Release("Vantage", "Windows", 1210), new Release("Kestrel", "macOS", 864));
        limn.components.table.Table<Release> table = new limn.components.table.Table<>(List.of(
                limn.components.table.Column.text("Name", Release::name).width(120).weight(1),
                limn.components.table.Column.text("Platform", Release::platform).width(100),
                limn.components.table.Column.numeric("Downloads", Release::downloads).width(124)));
        table.setRows(rows);
        table.setSort(table.columns().get(2), limn.components.table.SortOrder.DESCENDING);
        table.setSelectedRow(2);
        // Nothing here asks for it: the user moves a column by dragging its header, or with
        // Alt+Shift+Left and Right, and columns() answers the order as it stands.
        return scene(new SizedBox(360, 200, table));
    }
    // #endregion

    // #region gallery:scroll-view
    static Built scrollView() {
        Column tall = new Column();
        tall.gap(8);
        for (int i = 1; i <= 12; i++) {
            tall.add(new Label("Scrollable line " + i));
        }
        ScrollView scroller = new ScrollView(new Padding(limn.scene.Insets.all(12), tall));
        // ALWAYS, not the default: a bar that fades on idle is invisible in a still.
        scroller.setScrollbarPolicy(ScrollBar.Policy.ALWAYS);
        return scene(new SizedBox(320, 130, scroller));
    }
    // #endregion

    // #region gallery:split-pane
    static Built splitPane() {
        SplitPane split = SplitPane.horizontal(
                new Padding(limn.scene.Insets.all(12), new Label("Left")),
                new Padding(limn.scene.Insets.all(12), new Label("Right").setMuted(true)));
        split.setRatio(0.4f);
        return scene(new SizedBox(340, 130, split));
    }
    // #endregion

    // #region gallery:dialog
    static Built dialog() {
        // IN_SCENE, not the default native window: an overlay drawn inside the owner is
        // what one framebuffer can capture. The native-window mode is the same widget in
        // a window of its own, which a screenshot of this one would not contain.
        Column owner = new Column();
        owner.gap(8);
        owner.add(new Label("Owner content, dimmed by the scrim").setMuted(true));
        Built built = scene(new SizedBox(340, 140, owner));
        new Dialog("Discard changes?", "Your edits will be lost.")
                .setDisplayMode(DisplayMode.IN_SCENE)
                .addPrimaryButton("Keep editing", "cancel")
                .addDestructiveButton("Discard", "discard")
                .show(built.scene());
        return built;
    }
    // #endregion

    // #region gallery:color-picker
    static Built colorPicker() {
        ColorPicker picker = new ColorPicker();
        picker.setColor(limn.graphics.Color.rgb(0xAF7AFF));
        // Given no width to work with, each channel rail measures to an icon's width and
        // the sliders read as ticks. The box is what bounds it, and every rail then gets
        // the room left over on its line.
        return scene(new SizedBox(380, SizedBox.UNSET, picker));
    }
    // #endregion

    // #region gallery:color-picker-button
    static Built colorPickerButton() {
        // A chip and its hex, the picker in a dialog on a click. Every move in the picker is a
        // change, and so is Cancel, which puts the colour back: color() is always the answer.
        ColorPickerButton accent = new ColorPickerButton(Color.rgb(0xAF7AFF));
        accent.onChange(colour -> { });
        // A caption of the application's own, and none at all: a square chip for a dense column.
        ColorPickerButton highlight = new ColorPickerButton(Color.rgb(0xF59E0B)).setText("Highlight");
        ColorPickerButton chipOnly = new ColorPickerButton(Color.rgb(0x2BB673)).setText("");
        Row row = new Row();
        row.gap(12).crossAlignment(Flex.CrossAlignment.CENTER);
        row.add(accent);
        row.add(highlight);
        row.add(chipOnly);
        return scene(row);
    }
    // #endregion

    // #region gallery:print-preview
    static Built printPreview() {
        // The document is widgets cut into pages, and the preview shows the recording its PDF is
        // written from, so what it shows is what the printer and the file get.
        record Line(String item, int quantity, double price) {
        }
        limn.components.table.Table<Line> items = limn.components.table.Table.of(
                limn.components.table.Column.<Line>text("Item", Line::item).width(150).weight(1),
                limn.components.table.Column.<Line>numeric("Quantity", Line::quantity).width(100),
                limn.components.table.Column.<Line>currency("Price", Line::price,
                        Currency.getInstance("EUR")).width(110));
        items.setRows(List.of(new Line("Desk, oak", 2, 420), new Line("Office chair", 4, 189),
                new Line("Monitor arm", 4, 64.5), new Line("Cable tray", 6, 18.9),
                new Line("Filing cabinet", 1, 245), new Line("Desk lamp", 4, 39.9),
                new Line("Whiteboard", 1, 129)));
        Document order = Document.of(Paper.A5)
                .marginsMm(14, 12, 14, 12)
                .title("Order 4512")
                .header(page -> new Label("Harbor Lane Supplies").setStrong(true))
                .footer(page -> new Label("Page " + page.number() + " of " + page.count()).setMuted(true))
                .add(new Label("Order 4512, placed on 9 September 2026"))
                .add(items)
                .keepTogether(new Label("Total €2,501.00").setStrong(true));
        // A whole sheet in the view; FIT_WIDTH, the default, fills the width and scrolls.
        PrintPreview preview = new PrintPreview(order).setZoom(PrintPreview.Zoom.FIT_PAGE);
        return scene(new SizedBox(300, 400, preview));
    }
    // #endregion

    // #region gallery:image-view
    static Built imageView() {
        // A generated image rather than a file: the capture must not depend on an asset
        // that a checkout might not have.
        int size = 96;
        byte[] pixels = new byte[size * size * 4];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int i = (y * size + x) * 4;
                pixels[i] = (byte) (x * 255 / size);
                pixels[i + 1] = (byte) (y * 255 / size);
                pixels[i + 2] = (byte) 0xC0;
                pixels[i + 3] = (byte) 0xFF;
            }
        }
        ImageView view = new ImageView(new limn.graphics.Image(size, size, pixels));
        view.setPreferredSize(96, 96);
        // The picture can be dragged out, to a drop area of this program or to another one.
        view.setDragEnabled(true);
        return scene(view);
    }
    // #endregion

    // #region gallery:surface
    static Built surface() {
        // One surface at each level that casts a shadow, on the page's own canvas: what the
        // theme gives a card, a panel that covers and a dialog.
        Row row = new Row();
        row.gap(28).crossAlignment(Flex.CrossAlignment.CENTER);
        for (limn.components.Elevation level : List.of(limn.components.Elevation.RAISED,
                limn.components.Elevation.OVERLAY, limn.components.Elevation.MODAL)) {
            String name = level.name().charAt(0) + level.name().substring(1).toLowerCase(java.util.Locale.ROOT);
            row.add(new limn.components.Surface(
                    new limn.scene.layout.Padding(limn.scene.Insets.symmetric(18, 22), new Label(name)))
                    .setElevation(level));
        }
        // Room around the row for the widest shadow, which is painted outside its surface.
        return scene(new limn.scene.layout.Padding(limn.scene.Insets.all(40), row));
    }
    // #endregion

    // #region gallery:backdrop-panel
    static Built backdropPanel() {
        // A checkerboard, because the effect this panel exists for is refraction at the
        // rim, and a straight line bending as it passes under the edge is the only backdrop
        // that shows it. It scrolls diagonally, because a rim that bends a STILL grid is a
        // picture of distortion and a rim that bends a moving one is the effect happening.
        Theme theme = Theme.current();
        Widget<?> board = new Board() {
            private float offset;

            @Override
            protected limn.scene.Size onMeasure(limn.scene.Constraints constraints) {
                return new limn.scene.Size(constraints.maxWidth(), constraints.maxHeight());
            }

            @Override
            protected void onPaint(limn.graphics.Canvas canvas) {
                // Clipped to its own box: the squares are drawn from a cell outside each
                // edge so one sliding in is whole when it crosses, and without a clip that
                // overspill is what the picture shows: a board whose own edge walks
                // diagonally out of the frame.
                canvas.save();
                canvas.clipRect(0, 0, width(), height());
                float cell = 10;
                // Drawn from one cell outside the box on each side, so a square sliding in
                // is already whole when it crosses the edge.
                float shift = offset % (cell * 2);
                // From TWO cells outside, not one: the shift runs up to two cells, so a
                // single spare row leaves the top of the board unpainted once per cycle,
                // a seam that slides down the picture every time the pattern wraps.
                for (int row = -2; row * cell < height() + cell * 2; row++) {
                    for (int col = -2; col * cell < width() + cell * 2; col++) {
                        if (((row + col) & 1) != 0) {
                            continue;
                        }
                        canvas.fillRect(col * cell + shift, row * cell + shift,
                                cell, cell, theme.primary());
                    }
                }
                canvas.restore();
            }

            @Override
            protected void onAttached() {
                // 45°: x and y advance together, one point per frame at the capture's step.
                scene().addTicker(dt -> {
                    offset += (float) (dt * 12.5);
                    invalidate();
                    return true;
                });
            }
        };

        // Clear, not Wash: this is the variant that displaces the backdrop at the rim
        // instead of recolouring it flat. The tint is the page's own canvas at a little
        // under half: enough that the label keeps its contrast over either square, little
        // enough that the grid still visibly bends through it.
        BackdropPanel panel = new BackdropPanel(
                new limn.graphics.BackdropEffect.Clear(theme.background().withAlpha(0.45f), 12f, 0.45f),
                limn.scene.Insets.symmetric(20, 44),
                new Label("Clear glass"));
        panel.setCornerRadius(18);

        Stack stack = new Stack().alignment(Stack.Alignment.CENTER);
        stack.add(board);
        stack.add(panel);
        return scene(new SizedBox(340, 120, stack));
    }
    // #endregion

    // #region gallery:viewport-3d
    static Built viewport3d() {
        // The floor runs well past the frame: a plane that ends inside it puts a hard edge
        // across the picture and the scene reads as a tabletop rather than a ground.
        MeshData ground = Primitives.plane(30, 30);
        MeshData cube = Primitives.cube(1.6f);
        MeshData ball = Primitives.sphere(0.95f, 40, 60);
        Scene3D[] built = {null};

        Viewport3D viewport = new Viewport3D().setPreferredSize(320, 200);
        viewport.camera().eye(new Vec3(3.1f, 2.5f, 5.0f)).target(new Vec3(0.1f, 0.1f, 0));
        viewport.setController(new OrbitController(viewport.camera()));
        viewport.setRenderer((pass, seconds) -> {
            if (built[0] == null) {
                built[0] = pbrScene(ground, cube, ball);
            }
            float aspect = viewport.height() > 0 ? viewport.width() / viewport.height() : 1f;
            built[0].render(pass, viewport.camera(), aspect);
        });
        // Nothing in the render depends on the clock, so asking for a frame per tick still
        // produces identical pixels. It is also what stops the FIRST 3D frame in a window,
        // which comes out empty, from being the one the capture keeps.
        viewport.setRenderScale(0.5f);
        viewport.setAnimated(true);
        viewport.observeDispose(() -> {
            if (built[0] != null) {
                built[0].dispose();
            }
        });
        return scene(viewport);
    }

    /** A checkered floor, a metal cube and a glossy sphere, under two lights. */
    private static Scene3D pbrScene(MeshData ground, MeshData cube, MeshData ball) {
        Scene3D scene = new Scene3D()
                .background(new Vec4(0.06f, 0.05f, 0.09f, 1f))
                .ambient(new Vec3(0.05f, 0.05f, 0.07f))
                .exposure(1.15f)
                .castShadows(true);

        GpuTexture floor = Graphics3D.uploadTexture(
                checker(256, 8, 46, 44, 58, 188, 186, 200), Sampler.smooth());
        scene.root().add(new MeshNode(Graphics3D.upload(ground),
                Material.Pbr.of(1f, 1f, 1f).roughness(0.8f).textured(floor))
                .transform(Transform3D.at(new Vec3(0, -1f, 0))));
        // A dielectric, not a metal: there is no environment map in this scene, so a metal
        // has nothing to reflect and renders as a flat dark patch.
        scene.root().add(new MeshNode(Graphics3D.upload(cube),
                Material.Pbr.of(0.45f, 0.16f, 0.92f).metallic(0.1f).roughness(0.35f))
                .transform(new Transform3D(new Vec3(-1.35f, -0.2f, -0.1f),
                        Quat.fromAxisAngle(Vec3.UNIT_Y, 0.55f), Vec3.ONE)));
        scene.root().add(new MeshNode(Graphics3D.upload(ball),
                Material.Pbr.of(0.93f, 0.94f, 0.99f).metallic(0.2f).roughness(0.16f))
                .transform(Transform3D.at(new Vec3(1.3f, -0.05f, 0.45f))));

        scene.root().add(new LightNode(new Light.Directional(
                new Vec3(0.5f, 1.2f, 0.55f), new Vec3(1f, 0.97f, 0.92f), 3.4f)));
        scene.root().add(new LightNode(new Light.Point(
                new Vec3(-3.2f, 1.8f, 2.8f), new Vec3(0.6f, 0.45f, 1f), 14f, 14f)));
        return scene;
    }

    /** A checkerboard as pixels; the capture must not depend on an asset on disk. */
    private static TextureData checker(int size, int cells,
                                       int ar, int ag, int ab, int br, int bg, int bb) {
        byte[] pixels = new byte[size * size * 4];
        int cell = Math.max(1, size / cells);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean first = ((x / cell) + (y / cell)) % 2 == 0;
                int i = (y * size + x) * 4;
                pixels[i] = (byte) (first ? ar : br);
                pixels[i + 1] = (byte) (first ? ag : bg);
                pixels[i + 2] = (byte) (first ? ab : bb);
                pixels[i + 3] = (byte) 255;
            }
        }
        return new TextureData(size, size, pixels, ColorSpace.SRGB);
    }
    // #endregion

    // #region gallery:progress-indeterminate
    static Built progressIndeterminate() {
        // The sweep animates, so this entry is captured at a pinned scene time rather than
        // whenever the frame happened to land (see Gallery's fixed warmup).
        ProgressBar bar = new ProgressBar();
        bar.setIndeterminate(true).setPreferredWidth(280);
        return scene(bar);
    }
    // #endregion

    // #region gallery:bar-chart
    static Built barChart() {
        BarChart chart = BarChart.of(List.of("Q1", "Q2", "Q3", "Q4"),
                ChartSeries.of("Direct", 120, 145, 132, 168),
                ChartSeries.of("Partner", 80, 92, 105, 99));
        chart.setPreferredSize(380, 230);
        return scene(chart);
    }
    // #endregion

    // #region gallery:line-chart
    static Built lineChart() {
        LineChart chart = LineChart.of(List.of("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"),
                ChartSeries.of("p50", 24, 21, 26, 30, 28, 25, 27),
                ChartSeries.of("p99", 62, 58, 71, 88, 74, 66, 70));
        chart.setSmooth(true).setArea(true).setPreferredSize(380, 230);
        return scene(chart);
    }
    // #endregion

    // #region gallery:donut-chart
    static Built donutChart() {
        DonutChart chart = DonutChart.of(List.of("Direct", "Search", "Social", "Mail"),
                42, 31, 18, 9);
        // The hole is a slot, not a hole: whatever widget goes in it is laid out and drawn
        // like any other child, so a total, a label or a whole column can live there.
        Column centre = new Column();
        centre.gap(2).crossAlignment(Flex.CrossAlignment.CENTER);
        centre.add(new Label("100").setRole(Label.Role.TITLE));
        centre.add(new Label("sessions").setMuted(true));
        chart.setCenter(centre);
        chart.setPreferredSize(300, 230);
        return scene(chart);
    }
    // #endregion

    // ---------------------------------------------------------------- helper

    /**
     * Centres the widget on the fixed canvas, so an entry's PNG is the component and not
     * a component wedged into a corner. Nothing here measures anything: a measured size
     * would make the capture depend on which font happened to load first.
     */
    /**
     * A clock that advances a fixed step per read instead of following the wall.
     *
     * <p>The capture loop renders frames as fast as it can, so real elapsed time between
     * them is a fraction of a millisecond; a fade of 160 ms never finishes however many
     * frames are drawn, and the Dialog entry came out washed out mid-transition. Stepping
     * the clock in code makes the settled state reachable AND identical on every machine,
     * which wall-clock warmup could never be. {@code Scene}'s injectable clock exists for
     * exactly this.
     *
     * <p>The step stays under {@code Scene.MAX_TICK_SECONDS} so no tick is clamped.
     */
    /**
     * Milliseconds of scene time per captured frame: the step of {@link FrameClock}, and the
     * frame delay the site writes into the animations. One number, so a film cannot play at
     * a speed the toolkit never rendered it at.
     */
    static final long STEP_MS = 20;

    /**
     * The capture's clock: it advances once per FRAME, when the driver says so, and never
     * because somebody read it.
     *
     * <p>The first version advanced on every read ({@code () -> now += 20ms}), which is a
     * clock that runs faster the more of it you use. A scene reads its clock several times a
     * frame, so scene time was running about nine times real time: the indeterminate progress
     * bar crossed a sixth of its track between two captured frames, which is what "too fast
     * and not smooth" looks like, and every transition in every other film settled long
     * before the frame that was supposed to show it happening.
     */
    static final class FrameClock implements java.util.function.LongSupplier {

        private long nanos;

        @Override
        public long getAsLong() {
            return nanos;
        }

        /** One captured frame's worth of scene time. Called by the gallery driver. */
        void advance() {
            nanos += java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(STEP_MS);
        }
    }

    /**
     * Makes a whole-window screen filmable: the same pointer layer and stepped clock the
     * component scenes get, around the root widget of a screen somebody else built.
     *
     * <p>It takes the screen's root, in no scene, rather than a scene built around it: a scene's
     * root belongs to that scene, and a container refuses it, so a filmed showcase entry names
     * the widget it is built from beside the scene its still is built as.
     *
     * <p>The clock is the reason this exists rather than a pointer layer added at the call site.
     * A film is a sequence of rendered frames, not a recording of wall-clock time: with the real
     * clock, every hover fade in the film lands wherever the render rate happened to put it, so
     * two runs of the same script produce different frames and nothing downstream can tell that
     * from a change somebody made.
     */
    static Built filmable(Widget<?> screen, Widget<?> content) {
        PointerLayer pointer = new PointerLayer();
        FrameClock clock = new FrameClock();
        Stack root = new Stack().alignment(Stack.Alignment.CENTER);
        root.add(screen);
        Scene scene = new Scene(root, clock);
        // The arrow is the scene's front painter, not the last child of this stack. A child
        // paints under every overlay, so an in-scene dialog hides it completely; see
        // PointerLayer for the film that caught it.
        pointer.attachTo(scene);
        return new Built(scene, pointer, content, clock);
    }

    private static Built scene(Widget<?> widget) {
        Row centred = new Row();
        centred.mainAlignment(Flex.MainAlignment.CENTER)
                .crossAlignment(Flex.CrossAlignment.CENTER);
        centred.add(widget);
        // The pointer draws over the whole window in scene coordinates. It is on every scene,
        // animated or not: it paints nothing until it is moved, and a second scene shape for
        // the filmed entries is a second thing to keep true.
        PointerLayer pointer = new PointerLayer();
        FrameClock clock = new FrameClock();
        // CENTER, not the stack's default. The pointer used to be a second child filling the
        // window, which made it the bigger one and pinned the content to its top-left corner;
        // that is what the first filmed capture came out as. It is a front painter now and no
        // longer sizes anything, but the alignment stays: the padding below is what the content
        // is meant to sit inside.
        Stack root = new Stack().alignment(Stack.Alignment.CENTER);
        root.add(new Padding(limn.scene.Insets.all(20), centred));
        Scene scene = new Scene(root, clock);
        pointer.attachTo(scene);
        return new Built(scene, pointer, widget, clock);
    }

    /** A widget written inline, named so that it can be its own type argument. */
    private abstract static class Board extends Widget<Board> {
    }
}
