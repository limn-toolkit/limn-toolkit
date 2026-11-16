package limn.demo;

import limn.components.Avatar;
import limn.components.AvatarGroup;
import limn.components.Badge;
import limn.components.Slider;
import limn.components.Button;
import limn.components.ButtonGroup;
import limn.components.Checkbox;
import limn.components.ComboBox;
import limn.components.Field;
import limn.components.Label;
import limn.components.PasswordField;
import limn.components.ProgressBar;
import limn.components.RadioButton;
import limn.components.SearchField;
import limn.components.SegmentedControl;
import limn.components.Spinner;
import limn.components.TextArea;
import limn.components.TextField;
import limn.components.Theme;
import limn.components.ToolBar;
import limn.components.Tone;
import limn.components.Validation;
import limn.concurrent.Ui;
import limn.graphics.Icon;
import limn.i18n.I18nString;
import limn.i18n.NumberFormats;
import limn.i18n.PluralString;
import limn.icons.tabler.Tabler;
import limn.scene.Widget;
import limn.scene.layout.Column;
import limn.scene.layout.Expanded;
import limn.scene.layout.Flex;
import limn.scene.layout.Row;
import limn.scene.layout.SizedBox;
import java.util.List;
import java.util.function.Predicate;

/**
 * The controls every screen is made of, as the form they make: a new customer, with a toolbar
 * above it, its fields in two columns, the numbers its taxes and payments are checked by, the
 * choices of its account, and the actions under it.
 */
final class BasicsScene {

    /** The longest delivery instruction a courier's label holds. */
    private static final int INSTRUCTIONS_LIMIT = 120;

    private BasicsScene() {
    }

    static Widget<?> content() {
        TextField name = new TextField().setText("Halcyon Foods").setLeadingIcon(Tabler.outline("building"));
        Column page = Page.column();
        page.add(toolbar());
        page.add(Page.section(Text.CUSTOMER));
        page.add(customer(name));
        page.add(Page.section(Text.PAYMENT));
        page.add(payment());
        page.add(Page.section(Text.ACCOUNT));
        page.add(account());
        page.add(Page.section(Text.ONBOARDING));
        page.add(onboarding());
        page.add(new SizedBox(SizedBox.UNSET, 8));
        page.add(actions(name));
        page.add(Page.section(Text.BUTTON_STYLES));
        page.add(buttonStyles());
        page.add(Page.section(Text.OVERFLOW));
        page.add(overflowingToolBar());
        page.add(Page.section(Text.STATUS_PEOPLE));
        page.add(statusAndPeople());
        return Page.narrow(760, page);
    }

    /**
     * The record's commands, named for whoever cannot see their icons, and a search at the end.
     * In a narrow window the commands the bar has no room for move into its "More" menu, the
     * export first.
     */
    private static Widget<?> toolbar() {
        ToolBar bar = new ToolBar();
        bar.addItem(tool("user-plus", Text.NEW));
        bar.addItem(tool("copy", Text.DUPLICATE));
        bar.addItem(tool("printer", Text.PRINT));
        bar.addSeparator();
        bar.addItem(tool("file-export", Text.EXPORT));

        SearchField search = new SearchField();
        search.setPlaceholder(Text.SEARCH);
        search.setAccessibleName(Text.SEARCH);
        search.onSubmit(query -> Page.report(Text.SEARCHING.format(query)));

        Row row = Page.row(12, bar);
        row.add(Expanded.spacer(1));
        row.add(new SizedBox(260, SizedBox.UNSET, search));
        return row;
    }

    /**
     * A document's commands in a bar whose width a slider sets: narrowed, the commands it has no
     * room for move into its "…" menu, the trailing ones first, Save last of all because it is
     * the one that matters; the two toggles become check rows and the dividers at the edge of
     * what left are dropped.
     */
    private static Widget<?> overflowingToolBar() {
        ToolBar bar = new ToolBar();
        Button save = new Button(ShowcaseStrings.ACTION_SAVE).setIcon(Tabler.outline("device-floppy"));
        save.onAction(() -> Page.report(ShowcaseStrings.ACTION_SAVE.get()));
        bar.addItem(save);
        bar.setOverflowPriority(save, 10);
        bar.addItem(command("copy", Text.DUPLICATE));
        bar.addItem(command("printer", Text.PRINT));
        bar.addItem(command("file-export", Text.EXPORT));
        bar.addSeparator();
        Checkbox bold = new Checkbox(BidiScene.Text.BOLD).setChecked(true);
        bold.onChange(on -> Page.report(BidiScene.Text.BOLD.get()));
        Checkbox italic = new Checkbox(BidiScene.Text.ITALIC);
        italic.onChange(on -> Page.report(BidiScene.Text.ITALIC.get()));
        bar.addItem(bold);
        bar.addItem(italic);
        bar.addSeparator();
        bar.addItem(command("archive", IconsScene.Text.ARCHIVE));
        Button delete = command("trash", Text.DELETE).setDestructive(true);
        bar.addItem(delete);

        Narrowed narrowed = new Narrowed(bar);
        Slider width = new Slider(0.3f, 1f).setValue(1f);
        width.setAccessibleName(Text.BAR_WIDTH);
        width.onChange(narrowed::setFraction);
        Column column = new Column();
        column.gap(10).crossAlignment(Flex.CrossAlignment.STRETCH);
        column.add(Page.hint(Text.OVERFLOW_HINT));
        column.add(Page.row(12, new Label(Text.BAR_WIDTH).setLabelFor(width),
                Expanded.of(width, 1)));
        column.add(narrowed);
        return column;
    }

    /** A command with its icon and its words, as a document's tool bar shows them. */
    private static Button command(String icon, I18nString name) {
        Button button = new Button(name).setStyle(Button.Style.TERTIARY).setIcon(Tabler.outline(icon));
        button.onAction(() -> Page.report(name.get()));
        return button;
    }

    /** Lays its child out at a share of its own width, which the slider above it sets. */
    private static final class Narrowed extends Widget<Narrowed> {
        private float fraction = 1f;

        Narrowed(Widget<?> child) {
            add(child);
        }

        void setFraction(float value) {
            fraction = Math.max(0.05f, Math.min(1f, value));
            markNeedsLayout();
        }

        @Override
        protected limn.scene.Size onMeasure(limn.scene.Constraints constraints) {
            limn.scene.Size child = children().get(0).measure(limn.scene.Constraints.loose(
                    constraints.maxWidth() * fraction, constraints.maxHeight()));
            return constraints.constrain(constraints.maxWidth(), child.height());
        }

        @Override
        protected void onLayout() {
            float w = width() * fraction;
            limn.scene.Size child = children().get(0).measure(limn.scene.Constraints.loose(w, height()));
            children().get(0).layoutBox(isRightToLeft() ? width() - w : 0, 0, w, child.height());
        }
    }

    private static Button tool(String icon, I18nString name) {
        Button button = new Button("").setStyle(Button.Style.SECONDARY).setIcon(Tabler.outline(icon));
        button.setAccessibleName(name);
        button.setTooltip(name);
        button.onAction(() -> Page.report(name.get()));
        return button;
    }

    private static Widget<?> customer(TextField name) {
        TextField number = new TextField().setText("C-10482");
        number.setEnabled(false);

        TextField email = new TextField().setText("billing@halcyon").setLeadingIcon(Tabler.outline("mail"));
        Field emailField = new Field(Text.EMAIL, email).setRequired(true);
        Runnable checkEmail = () -> {
            String text = email.text().strip();
            int at = text.indexOf('@');
            boolean ok = text.isEmpty() || at > 0 && text.indexOf('.', at) > at + 1 && !text.endsWith(".");
            if (ok) {
                emailField.clearValidation();
            } else {
                emailField.setValidation(Validation.ERROR, Text.EMAIL_INVALID);
            }
        };
        checkEmail.run();
        email.onChange(text -> checkEmail.run());

        // A mask whose literals hold a digit, the country code's 1: an area code typed or set
        // from code keeps every digit, a 1 included, and is never read as the literal.
        TextField phone = new TextField().setMask("+1 (000) 000-0000")
                .setPlaceholder("+1 (415) 555-0123").setLeadingIcon(Tabler.outline("phone"));
        Field phoneField = new Field(Text.PHONE, phone).setValidation(Validation.INFO, Text.PHONE_HINT);

        TextField user = new TextField().setText("hal").setLeadingIcon(Tabler.outline("user"));
        Field userField = new Field(Text.USERNAME, user);
        Runnable checkUser = () -> {
            if (user.text().strip().length() < 4) {
                userField.setValidation(Validation.WARNING, Text.USERNAME_SHORT);
            } else {
                userField.clearValidation();
            }
        };
        checkUser.run();
        user.onChange(text -> checkUser.run());

        TextField coupon = new TextField().setText("SPRING10");
        Field couponField = new Field(Text.COUPON, coupon);
        coupon.setTrailingButton(Tabler.outline("rosette-discount-check"), Text.APPLY_COUPON, () -> {
            boolean known = coupon.text().strip().equalsIgnoreCase("SPRING10");
            couponField.setValidation(known ? Validation.SUCCESS : Validation.ERROR,
                    known ? Text.COUPON_APPLIED : Text.COUPON_UNKNOWN);
        });
        coupon.onChange(text -> couponField.clearValidation());

        // The mask's pattern is syntax a reader cannot word, so the field's helper says it.
        TextField serial = new TextField().setPlaceholder("AAA-0000-**").setMask("AAA-0000-**");
        serial.onChange(text -> {
            if (serial.isMaskComplete()) {
                Page.report(Text.SERIAL_COMPLETE.format(text));
            }
        });

        PasswordField password = new PasswordField();
        password.setText("harvest-2026");
        Checkbox reveal = new Checkbox(Checkbox.Variant.SWITCH, Text.REVEAL);
        reveal.onChange(password::setRevealed);
        Row passwordRow = Page.row(12, Expanded.of(password, 1), reveal);

        TextArea notes = new TextArea();
        notes.setText("""
                Prefers deliveries before 10 a.m. Dock 3 at the rear of the building.
                Invoices go to accounts payable, with the purchase order number on every page.
                Seasonal menu changes in March and September: expect larger orders of dry goods.
                Contact for complaints: the shift manager on duty.""");
        Checkbox wrap = new Checkbox(Checkbox.Variant.SWITCH, Text.WRAP);
        wrap.onChange(notes::setSoftWrap);
        Column notesBox = new Column();
        notesBox.gap(8).crossAlignment(Flex.CrossAlignment.STRETCH);
        notesBox.add(new SizedBox(SizedBox.UNSET, 104, notes));
        notesBox.add(Page.row(0, wrap));

        TextArea instructions = new TextArea().setSoftWrap(true);
        instructions.setText("Leave the boxes with the security desk if the loading dock is closed, "
                + "and call the number on the order so somebody comes down to sign for them.");
        Field instructionsField = new Field(Text.INSTRUCTIONS, instructions,
                new SizedBox(SizedBox.UNSET, 104, instructions));
        Runnable checkInstructions = () -> {
            if (instructions.text().length() > INSTRUCTIONS_LIMIT) {
                instructionsField.setValidation(Validation.ERROR,
                        Text.INSTRUCTIONS_LONG.format(INSTRUCTIONS_LIMIT));
            } else {
                instructionsField.clearValidation();
            }
        };
        Page.followLanguage(checkInstructions);
        instructions.onChange(text -> checkInstructions.run());

        Column form = new Column();
        form.gap(16).crossAlignment(Flex.CrossAlignment.STRETCH);
        form.add(Page.columns(new Field(Text.NAME, name).setRequired(true), new Field(Text.NUMBER, number)));
        form.add(Page.columns(emailField, phoneField));
        form.add(Page.columns(userField, couponField));
        form.add(Page.columns(new Field(Text.SERIAL, serial).setHelperText(Text.SERIAL_HELP),
                new Field(Text.PASSWORD, password, passwordRow)));
        form.add(Page.columns(new Field(Text.NOTES, notes, notesBox), instructionsField));
        return form;
    }

    /**
     * Numbers that carry their own check digits, each masked to its layout and checked once every
     * position is filled: a Brazilian taxpayer's CPF, a German IBAN, whose country is a literal of
     * the mask and so is never typed, and a card number. The card holds the sandbox test number
     * with its last digit off by one, so the page shows the error the check gives.
     */
    private static Widget<?> payment() {
        TextField cpf = new TextField().setMask("000.000.000-00").setPlaceholder("000.000.000-00")
                .setLeadingIcon(Tabler.outline("id"));
        cpf.setText("123.456.789-09");
        Field cpfField = checked(new Field(Text.CPF, cpf), cpf, Documents::cpfValid, Text.CHECK_DIGITS_MATCH,
                Text.CPF_INVALID);

        TextField iban = new TextField().setMask("'DE'00 0000 0000 0000 0000 00")
                .setPlaceholder("DE00 0000 0000 0000 0000 00").setLeadingIcon(Tabler.outline("building-bank"));
        iban.setText("DE89 3704 0044 0532 0130 00");
        Field ibanField = checked(new Field(Text.IBAN, iban), iban, Documents::ibanValid,
                Text.CHECK_DIGITS_MATCH, Text.IBAN_INVALID);

        TextField card = new TextField().setMask("0000 0000 0000 0000").setPlaceholder("0000 0000 0000 0000")
                .setLeadingIcon(Tabler.outline("credit-card"));
        card.setText("4111 1111 1111 1112");
        Field cardField = checked(new Field(Text.CARD, card), card, Documents::luhnValid, Text.CARD_VALID,
                Text.CARD_INVALID);

        // A limit is an amount in a currency: two controls under one caption, which the field
        // publishes as a group named by it, each part keeping its own name.
        Spinner amount = new Spinner(0, 1_000_000, 500).setValue(25_000);
        amount.setAccessibleName(TransferScene.Text.AMOUNT);
        ComboBox<String> currency = new ComboBox<>(List.of("BRL", "EUR", "USD")).setSelectedIndex(1);
        currency.setAccessibleName(DialogsScene.Text.CURRENCY);
        Row limit = Page.row(8, Expanded.of(amount, 1), new SizedBox(96, SizedBox.UNSET, currency));

        Column form = new Column();
        form.gap(16).crossAlignment(Flex.CrossAlignment.STRETCH);
        form.add(Page.columns(cpfField, ibanField));
        form.add(Page.columns(cardField, new Field(Text.CREDIT_LIMIT, limit)
                .setHelperText(Text.CREDIT_LIMIT_HELP)));
        return form;
    }

    /**
     * Checks a masked {@code text} with {@code valid} after every edit and says the verdict on its
     * {@code field}: nothing while a position is still to fill, then {@code ok} in the success state
     * or {@code wrong} in the error state.
     */
    private static Field checked(Field field, TextField text, Predicate<String> valid, I18nString ok,
                                 I18nString wrong) {
        Runnable check = () -> {
            if (!text.isMaskComplete()) {
                field.clearValidation();
                return;
            }
            boolean passes = valid.test(text.text());
            field.setValidation(passes ? Validation.SUCCESS : Validation.ERROR, passes ? ok : wrong);
        };
        check.run();
        text.onChange(typed -> check.run());
        return field;
    }

    private static Widget<?> account() {
        ButtonGroup type = new ButtonGroup();
        Row types = new Row();
        types.gap(20).crossAlignment(Flex.CrossAlignment.CENTER);
        for (I18nString name : new I18nString[] {Text.COMPANY, Text.PERSON, Text.PUBLIC_SECTOR}) {
            RadioButton radio = new RadioButton(name);
            radio.onChange(on -> {
                if (on) {
                    Page.report(Text.CHOSEN.format(Text.TYPE.get(), Page.plain(name)));
                }
            });
            type.add(radio);
            types.add(radio);
        }
        type.setSelectedIndex(0);
        type.members().get(2).setEnabled(false); // public bodies are opened by the back office

        SegmentedControl cycle = new SegmentedControl(Text.MONTHLY, Text.QUARTERLY, Text.YEARLY)
                .setSelectedIndex(0);
        cycle.onSelect(index -> Page.report(Text.CHOSEN.format(Text.CYCLE.get(), cycle.segment(index))));

        SegmentedControl prices = new SegmentedControl(Text.RETAIL, Text.WHOLESALE).setSelectedIndex(1);
        prices.setEnabled(false); // follows the customer type

        Widget<?>[] billing = {
                new Checkbox(Text.EMAIL_INVOICES).setChecked(true),
                new Checkbox(Text.PAPER_INVOICES),
                disabled(new Checkbox(Text.TAX_EXEMPT).setChecked(true))};
        Widget<?>[] access = {
                new Checkbox(Checkbox.Variant.SWITCH, Text.ACTIVE).setChecked(true),
                new Checkbox(Checkbox.Variant.SWITCH, Text.PORTAL),
                disabled(new Checkbox(Checkbox.Variant.SWITCH, Text.CREDIT_HOLD))};

        // Line by line across the two columns rather than a column of each: the radio buttons
        // are shorter than the segmented control and a check box shorter than a switch, so two
        // columns stacked on their own put the radios 3 pt above the control's middle and each
        // check box further above its switch, 2, 6 and then 10 pt, measured.
        Column choices = new Column();
        choices.gap(4).crossAlignment(Flex.CrossAlignment.STRETCH);
        // Captions drawn as a field's are, in the label font and muted, so the choices read as the same
        // form as the fields above them.
        choices.add(Page.columns(caption(new Label(Text.TYPE)), caption(Labelled.caption(Text.CYCLE, cycle))));
        choices.add(Page.lines(types, Page.row(0, cycle)));
        Column options = new Column();
        options.gap(8).crossAlignment(Flex.CrossAlignment.STRETCH);
        options.add(Page.columns(caption(new Label(Text.BILLING)), caption(new Label(Text.ACCESS))));
        for (int i = 0; i < billing.length; i++) {
            options.add(Page.lines(Page.row(0, billing[i]), Page.row(0, access[i])));
        }

        // A box the account cannot be opened without: it keeps its own words, and the field
        // around it adds the line and says it is required.
        Checkbox terms = new Checkbox(Text.TERMS);
        Field termsField = new Field(null, terms, Page.row(0, terms)).setRequired(true)
                .setHelperText(Text.TERMS_HELP);

        Column form = new Column();
        form.gap(16).crossAlignment(Flex.CrossAlignment.STRETCH);
        form.add(choices);
        form.add(options);
        form.add(Page.columns(new Field(Text.PRICES, prices, Page.row(0, prices)), termsField));
        return form;
    }

    /** A caption in a field caption's style: the label font, muted. */
    private static Label caption(Label label) {
        return label.setRole(Label.Role.LABEL).setMuted(true);
    }

    private static Checkbox disabled(Checkbox box) {
        box.setEnabled(false);
        return box;
    }

    private static Widget<?> onboarding() {
        float done = 0.4f;
        ProgressBar profile = new ProgressBar().setProgress(done);
        Label percent = new Label(NumberFormats.percent(0).apply(done)).setRole(Label.Role.LABEL).setMuted(true);
        ProgressBar credit = new ProgressBar();
        // Once the page is in a scene: the bar runs on the scene's clock, and has none before.
        Ui.postDelayed(() -> credit.setIndeterminate(true), 0);
        // The percentage on the caption's line: beside the bar, the bar was centred on the
        // label's height, 4 pt lower under its caption than the credit check's bar and 38 pt
        // shorter than the column, measured.
        return Page.columns(
                Page.fieldWithValue(Text.PROFILE, profile, percent),
                new Field(Text.CREDIT, credit));
    }

    /**
     * The three looks a button is drawn in, plain and destructive: the one action a view is for,
     * the others beside it, the quiet one that should not compete; and each in danger for what
     * deletes or discards.
     */
    private static Widget<?> buttonStyles() {
        Column rows = new Column();
        rows.gap(12);
        rows.add(Page.row(12, styled(Text.APPROVE, Button.Style.PRIMARY, false),
                styled(Text.SAVE_DRAFT, Button.Style.SECONDARY, false),
                styled(Text.SKIP, Button.Style.TERTIARY, false)));
        rows.add(Page.row(12, styled(Text.DELETE_ORDER, Button.Style.PRIMARY, true),
                styled(Text.DISCARD_DRAFT, Button.Style.SECONDARY, true),
                styled(Text.REMOVE_LINE, Button.Style.TERTIARY, true)));
        return rows;
    }

    private static Button styled(I18nString caption, Button.Style style, boolean destructive) {
        Button button = new Button(caption).setStyle(style).setDestructive(destructive);
        button.onAction(() -> Page.report(Page.plain(caption)));
        return button;
    }

    /**
     * Badges of every tone, a count past what it shows, a dot and an icon; people as avatars, two
     * with pictures, and a group of approvers past the four it draws.
     */
    private static Widget<?> statusAndPeople() {
        Column rows = new Column();
        rows.gap(16);
        rows.add(Page.row(8,
                new Badge(ShowcaseStrings.ORDERS_CANCELLED).setTone(Tone.NEUTRAL),
                new Badge(ShowcaseStrings.ORDERS_SHIPPED).setTone(Tone.ACCENT),
                new Badge(ShowcaseStrings.ORDERS_OPEN).setTone(Tone.INFO),
                new Badge(ShowcaseStrings.ORDERS_PAID).setTone(Tone.SUCCESS),
                new Badge(Text.DUE_SOON).setTone(Tone.WARNING),
                new Badge(ShowcaseStrings.ORDERS_OVERDUE).setTone(Tone.DANGER)));
        Badge alerts = Badge.ofCount(128).setTone(Tone.DANGER);
        rows.add(Page.row(8,
                new Label(Text.INBOX), Badge.ofCount(3).setTone(Tone.ACCENT),
                new SizedBox(12, 1),
                new Label(Text.ALERTS), alerts,
                new SizedBox(12, 1),
                new Label("Ana Lima"), Badge.dot(Text.UNREAD).setTone(Tone.ACCENT),
                new SizedBox(12, 1),
                new Badge(Tabler.outline("circle-check"), Text.SYNCED).setTone(Tone.SUCCESS)));
        AvatarGroup approvers = new AvatarGroup(new Avatar("Ana Lima"),
                new Avatar("Rui Costa").setImage(Pictures.PORTRAIT_RUI),
                new Avatar("Mei Chen").setImage(Pictures.PORTRAIT_MEI), new Avatar("Omar Haddad"),
                new Avatar("Lena Vogel"), new Avatar("Kofi Mensah"), new Avatar("Ines Duarte"));
        approvers.setAccessibleName(Text.APPROVERS);
        rows.add(Page.row(12,
                new Avatar("Ana Lima"),
                new Avatar("Rui Costa").setImage(Pictures.PORTRAIT_RUI),
                new Avatar("Mei Chen").setImage(Pictures.PORTRAIT_MEI),
                new Avatar("Omar Haddad"),
                new SizedBox(24, 1),
                new Label(Text.APPROVERS).setMuted(true), approvers));
        return rows;
    }

    private static Widget<?> actions(TextField name) {
        Icon check = Tabler.outline("check");
        Button save = new Button(Text.SAVE).setIcon(check);
        save.onAction(() -> Page.report(Text.SAVED.format(name.text().strip())));
        Button saveNew = new Button(Text.SAVE_NEW).setStyle(Button.Style.SECONDARY);
        saveNew.onAction(() -> Page.report(Text.SAVED.format(name.text().strip())));
        Button delete = new Button(Text.DELETE).setStyle(Button.Style.SECONDARY).setDestructive(true)
                .setIcon(Tabler.outline("trash"));
        delete.setEnabled(false); // nothing to delete before the first save
        return Page.row(12, save, saveNew, delete);
    }

    /** What this page says, ready for translation. */
    static final class Text {
        private Text() {
        }

        static final I18nString NEW = new I18nString("showcase.inputs.new", "New customer");
        static final I18nString DUPLICATE = new I18nString("showcase.inputs.duplicate", "Duplicate");
        static final I18nString PRINT = new I18nString("showcase.inputs.print", "Print");
        static final I18nString EXPORT = new I18nString("showcase.inputs.export", "Export");
        static final I18nString SEARCH = new I18nString("showcase.inputs.search", "Search customers");
        static final I18nString SEARCHING = new I18nString("showcase.inputs.searching", "Searching for “{0}”");

        static final I18nString CUSTOMER = new I18nString("showcase.inputs.customer", "Customer");
        static final I18nString NAME = new I18nString("showcase.inputs.name", "&Name");
        static final I18nString NUMBER = new I18nString("showcase.inputs.number", "Customer number");
        static final I18nString EMAIL = new I18nString("showcase.inputs.email", "Billing e&mail");
        static final I18nString EMAIL_INVALID =
                new I18nString("showcase.inputs.emailInvalid", "Enter an address like name@example.com.");
        static final I18nString PHONE = new I18nString("showcase.inputs.phone", "&Phone");
        static final I18nString PHONE_HINT =
                new I18nString("showcase.inputs.phoneHint", "Include the area code.");
        static final I18nString USERNAME = new I18nString("showcase.inputs.username", "Portal &user name");
        static final I18nString USERNAME_SHORT =
                new I18nString("showcase.inputs.usernameShort", "Use at least 4 characters.");
        static final I18nString COUPON = new I18nString("showcase.inputs.coupon", "&Discount code");
        static final I18nString APPLY_COUPON = new I18nString("showcase.inputs.applyCoupon", "Apply code");
        static final I18nString COUPON_APPLIED =
                new I18nString("showcase.inputs.couponApplied", "10% off every order this quarter.");
        static final I18nString COUPON_UNKNOWN =
                new I18nString("showcase.inputs.couponUnknown", "This code does not exist.");
        static final I18nString SERIAL = new I18nString("showcase.inputs.serial", "Device &serial number");
        static final I18nString SERIAL_HELP = new I18nString("showcase.inputs.serialHelp",
                "Three letters, four digits and two more, as on the device's label.");
        static final I18nString SERIAL_COMPLETE =
                new I18nString("showcase.inputs.serialComplete", "Serial number {0} complete");
        static final I18nString PASSWORD = new I18nString("showcase.inputs.password", "Portal pass&word");
        static final I18nString REVEAL = new I18nString("showcase.inputs.reveal", "Show");
        static final I18nString NOTES = new I18nString("showcase.inputs.notes", "No&tes");
        static final I18nString WRAP = new I18nString("showcase.inputs.wrap", "Wrap lines");
        static final I18nString INSTRUCTIONS =
                new I18nString("showcase.inputs.instructions", "Delivery instructions");
        static final PluralString INSTRUCTIONS_LONG = PluralString.of("showcase.inputs.instructionsLong",
                "Keep it to {0} character.", "Keep it to {0} characters.");

        static final I18nString PAYMENT = new I18nString("showcase.inputs.payment", "Tax and payment");
        static final I18nString CPF = new I18nString("showcase.inputs.cpf", "CPF (Brazil)");
        static final I18nString CPF_INVALID =
                new I18nString("showcase.inputs.cpfInvalid", "Not a valid CPF. Look for a mistyped digit.");
        static final I18nString IBAN = new I18nString("showcase.inputs.iban", "IBAN (Germany)");
        static final I18nString IBAN_INVALID =
                new I18nString("showcase.inputs.ibanInvalid", "Not a valid IBAN. Look for a mistyped digit.");
        static final I18nString CHECK_DIGITS_MATCH =
                new I18nString("showcase.inputs.checkDigitsMatch", "The check digits match.");
        static final I18nString CARD = new I18nString("showcase.inputs.card", "Card number");
        static final I18nString CARD_VALID =
                new I18nString("showcase.inputs.cardValid", "Passes the card number check.");
        static final I18nString CARD_INVALID = new I18nString("showcase.inputs.cardInvalid",
                "Fails the card number check. Look for a mistyped digit.");
        static final I18nString CREDIT_LIMIT = new I18nString("showcase.inputs.creditLimit", "Credit limit");
        static final I18nString CREDIT_LIMIT_HELP = new I18nString("showcase.inputs.creditLimitHelp",
                "Orders past it wait for the back office.");

        static final I18nString ACCOUNT = new I18nString("showcase.inputs.account", "Account");
        static final I18nString TYPE = new I18nString("showcase.inputs.type", "Customer type");
        static final I18nString COMPANY = new I18nString("showcase.inputs.company", "Compan&y");
        static final I18nString PERSON = new I18nString("showcase.inputs.person", "&Individual");
        static final I18nString PUBLIC_SECTOR = new I18nString("showcase.inputs.publicSector", "Public sector");
        static final I18nString CYCLE = new I18nString("showcase.inputs.cycle", "Billing cycle");
        static final I18nString MONTHLY = new I18nString("showcase.inputs.monthly", "Monthly");
        static final I18nString QUARTERLY = new I18nString("showcase.inputs.quarterly", "Quarterly");
        static final I18nString YEARLY = new I18nString("showcase.inputs.yearly", "Yearly");
        static final I18nString PRICES = new I18nString("showcase.inputs.prices", "Price list");
        static final I18nString RETAIL = new I18nString("showcase.inputs.retail", "Retail");
        static final I18nString WHOLESALE = new I18nString("showcase.inputs.wholesale", "Wholesale");
        static final I18nString BILLING = new I18nString("showcase.inputs.billing", "Invoices");
        static final I18nString EMAIL_INVOICES = new I18nString("showcase.inputs.emailInvoices", "Send &by email");
        static final I18nString PAPER_INVOICES = new I18nString("showcase.inputs.paperInvoices", "Send on pape&r");
        static final I18nString TAX_EXEMPT = new I18nString("showcase.inputs.taxExempt", "Tax exempt");
        static final I18nString ACCESS = new I18nString("showcase.inputs.access", "Access");
        static final I18nString ACTIVE = new I18nString("showcase.inputs.active", "Active");
        static final I18nString PORTAL = new I18nString("showcase.inputs.portal", "Customer portal");
        static final I18nString CREDIT_HOLD = new I18nString("showcase.inputs.creditHold", "Credit hold");
        static final I18nString TERMS = new I18nString("showcase.inputs.terms",
                "The customer accepted the credit terms");
        static final I18nString TERMS_HELP = new I18nString("showcase.inputs.termsHelp",
                "Needed before the first order on credit.");
        static final I18nString CHOSEN = new I18nString("showcase.inputs.chosen", "{0}: {1}");

        static final I18nString ONBOARDING = new I18nString("showcase.inputs.onboarding", "Onboarding");
        static final I18nString PROFILE = new I18nString("showcase.inputs.profile", "Profile complete");
        static final I18nString CREDIT = new I18nString("showcase.inputs.credit", "Credit check");

        static final I18nString SAVE = new I18nString("showcase.inputs.save", "Save &customer");
        static final I18nString SAVE_NEW = new I18nString("showcase.inputs.saveNew", "Save and &add another");
        static final I18nString DELETE = new I18nString("showcase.inputs.delete", "Delete");
        static final I18nString OVERFLOW =
                new I18nString("showcase.inputs.overflow", "A tool bar narrower than its commands");
        static final I18nString OVERFLOW_HINT = new I18nString("showcase.inputs.overflowHint",
                "Narrow the bar: what does not fit moves into its … menu, the last commands first and Save last of all.");
        static final I18nString BAR_WIDTH = new I18nString("showcase.inputs.barWidth", "Bar width");
        static final I18nString SAVED = new I18nString("showcase.inputs.saved", "Saved {0}");

        static final I18nString BUTTON_STYLES = new I18nString("showcase.inputs.buttonStyles", "Button styles");
        static final I18nString APPROVE = new I18nString("showcase.inputs.approve", "Approve");
        static final I18nString SAVE_DRAFT = new I18nString("showcase.inputs.saveDraft", "Save draft");
        static final I18nString SKIP = new I18nString("showcase.inputs.skip", "Skip");
        static final I18nString DELETE_ORDER = new I18nString("showcase.inputs.deleteOrder", "Delete order");
        static final I18nString DISCARD_DRAFT = new I18nString("showcase.inputs.discardDraft", "Discard draft");
        static final I18nString REMOVE_LINE = new I18nString("showcase.inputs.removeLine", "Remove line");

        static final I18nString STATUS_PEOPLE = new I18nString("showcase.inputs.statusPeople", "Status and people");
        static final I18nString DUE_SOON = new I18nString("showcase.inputs.dueSoon", "Due soon");
        static final I18nString INBOX = new I18nString("showcase.inputs.inbox", "Inbox");
        static final I18nString ALERTS = new I18nString("showcase.inputs.alerts", "Alerts");
        static final I18nString UNREAD = new I18nString("showcase.inputs.unread", "Unread");
        static final I18nString SYNCED = new I18nString("showcase.inputs.synced", "Synced");
        static final I18nString APPROVERS = new I18nString("showcase.inputs.approvers", "Approvers");
    }
}
