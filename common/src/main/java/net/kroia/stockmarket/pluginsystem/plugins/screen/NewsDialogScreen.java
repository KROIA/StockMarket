package net.kroia.stockmarket.pluginsystem.plugins.screen;

import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.QuestionWindow;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * A confirmation dialog with one option checkbox (SM-411 stack reset), which ModUtilities' QuestionScreen does not
 * offer. All other news questions and messages use QuestionScreen / InfoScreen (SM-550).
 * <p>
 * Closing it (Cancel, ESC, inventory key) returns to the same parent screen instance, so the news plugin window keeps
 * its state. {@code onConfirm} runs after the dialog closed.
 */
public class NewsDialogScreen extends StockMarketGuiScreen {

    /** Font scale of the dialog body lines (matches the news window's meta scale). */
    private static final float BODY_SCALE = 0.8f;
    /** Dialog panel background (matches the former details-popup panel color). */
    private static final int PANEL_BACKGROUND = 0xFF3B3B3B;

    private final Frame panel = new Frame();
    private final Label titleLabel;
    private final VerticalListView linesList = new VerticalListView();
    private final Button primaryButton;
    private final Button cancelButton;
    private final CheckBox optionCheckBox;
    /** Runs after the dialog closed when the Confirm button was pressed. */
    private final Runnable onConfirm;
    /** The unwrapped body lines; wrapped to the panel width in {@link #updateLayout}. */
    private final List<String> rawLines;

    /**
     * SM-411: a confirmation dialog with one option checkbox above Confirm/Cancel.
     *
     * @param parent         the screen to return to on close/cancel
     * @param title          the dialog title
     * @param lines          the body lines (the question / context)
     * @param confirmLabel   the label of the confirm button
     * @param optionLabel    the label of the option checkbox
     * @param defaultChecked the initial state of the checkbox
     * @param onConfirm      runs after the dialog closed when the user confirmed, with the
     *                       checkbox state
     * @return the dialog screen, ready for {@code GuiScreen.setScreen}
     */
    public static NewsDialogScreen confirmDialogWithOption(Screen parent, Component title, List<String> lines,
                                                           Component confirmLabel, Component optionLabel,
                                                           boolean defaultChecked, Consumer<Boolean> onConfirm) {
        CheckBox option = new CheckBox(optionLabel.getString());
        option.setChecked(defaultChecked);
        return new NewsDialogScreen(parent, title, lines, confirmLabel,
                () -> onConfirm.accept(option.isChecked()), option);
    }

    private NewsDialogScreen(Screen parent, Component title, List<String> lines,
                             Component primaryLabel, Runnable onConfirm, CheckBox optionCheckBox) {
        super(title, parent);
        this.onConfirm = onConfirm;
        this.optionCheckBox = optionCheckBox;
        this.rawLines = new ArrayList<>(lines);

        titleLabel = new Label(title.getString());
        titleLabel.setAlignment(Label.Alignment.CENTER);

        linesList.setLayout(new LayoutVertical(0, 0, true, false));

        primaryButton = new Button(primaryLabel.getString(), this::onPrimaryPressed);
        cancelButton = new Button(QuestionWindow.word("cancel"), this::onClose);

        panel.setBackgroundColor(PANEL_BACKGROUND);
        panel.addChild(titleLabel);
        panel.addChild(linesList);
        panel.addChild(primaryButton);
        panel.addChild(cancelButton);
        panel.addChild(optionCheckBox);
        addElement(panel);
    }

    /** Confirm: close first (back to the parent screen), then run the callback. */
    private void onPrimaryPressed() {
        onClose();
        onConfirm.run();
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = StockMarketGuiElement.padding;
        int s = StockMarketGuiElement.spacing;
        int eh = StockMarketGuiElement.defaultElementHeight;
        int w = getWidth();
        int h = getHeight();

        // Body sizing: wrap all lines for the target width, then shrink the panel
        // height to the content (clamped to the window).
        int panelW = Math.min(Math.max(280, w * 60 / 100), Math.max(80, w - 2 * p));
        int textW = panelW - 2 * p - linesList.getScrollbarThickness();
        int lineH = NewsUiText.lineHeight(panel, BODY_SCALE);

        linesList.removeChilds();
        int contentH = 0;
        for (String raw : rawLines) {
            for (String wrapped : NewsUiText.wrapText(panel, raw, textW, BODY_SCALE)) {
                Label line = new Label(wrapped);
                line.setPadding(0);
                line.setTextFontScale(BODY_SCALE);
                line.setHeight(lineH);
                linesList.addChild(line);
                contentH += lineH;
            }
        }

        int optionH = eh + s;
        int maxPanelH = Math.max(100, h - 2 * p);
        int panelH = Math.min(eh + s + contentH + s + optionH + eh + 3 * p, maxPanelH);
        panel.setBounds((w - panelW) / 2, (h - panelH) / 2, panelW, panelH);

        titleLabel.setBounds(p, p, panelW - 2 * p, eh);
        int buttonsY = panelH - p - eh;
        optionCheckBox.setBounds(p, buttonsY - optionH, panelW - 2 * p, eh);
        linesList.setBounds(p, titleLabel.getBottom() + s,
                panelW - 2 * p, buttonsY - optionH - s - titleLabel.getBottom() - s);
        int halfW = (panelW - 2 * p - s) / 2;
        primaryButton.setBounds(p, buttonsY, halfW, eh);
        cancelButton.setBounds(p + halfW + s, buttonsY, panelW - 2 * p - halfW - s, eh);
    }
}
