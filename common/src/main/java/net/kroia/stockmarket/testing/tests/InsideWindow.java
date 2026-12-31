package net.kroia.stockmarket.testing.tests;

import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.EmptyButton;
import net.kroia.modutilities.gui.elements.HorizontalListView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.stockmarket.screen.investment.InvestmentOrderPanel;
import net.minecraft.client.gui.screens.Screen;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * SM-559, client thread only: elements of a screen that are cut off by a parent or the window (not drawn or not
 * clickable there), clickable siblings that cover each other, and texts lying under a clickable sibling. Copy of the
 * idea of BankSystem's test helper.
 */
final class InsideWindow {
    private InsideWindow() {}

    /** Declared by an element below GuiElement: it takes clicks. */
    private static final Set<String> CLICK_METHODS = Set.of("mouseClicked", "mouseClickedOverElement", "mouseClickedInternal");

    /**
     * One problem.
     *
     * @param label true for a plain (not clickable) element, false for a control or a container of controls
     * @param id    stable across languages: what is wrong and where in the element tree
     * @param text  the readable description with both rectangles
     */
    record Find(boolean label, String id, String text) {}

    /** What one check collects: the problems, and the clickable elements it really looked at. */
    record Result(List<Find> finds, List<GuiElement> controls) {}

    static List<Find> check(Screen screen) {
        return check(screen, e -> false).finds();
    }

    /** @param hidden elements a screen switches off on purpose without disabling them; they are skipped */
    static Result check(Screen screen, Predicate<GuiElement> hidden) {
        var gui = ((GuiScreen) screen).getGui();
        float scale = gui.getGuiScale();
        Result out = new Result(new ArrayList<>(), new ArrayList<>());
        siblings(gui.getElements(), new Rectangle(0, 0, Math.round(screen.width / scale), Math.round(screen.height / scale)),
                null, "", hidden, out);
        return out;
    }

    private static void siblings(List<GuiElement> elements, Rectangle area, GuiElement parent, String path,
                                 Predicate<GuiElement> hidden, Result out) {
        List<GuiElement> controls = new ArrayList<>(), texts = new ArrayList<>();
        List<String> paths = new ArrayList<>(), textPaths = new ArrayList<>();
        for (int i = 0; i < elements.size(); i++) {
            GuiElement e = elements.get(i);
            // "Filler": the empty background piece that widens a table header over its scroll bar; no text, no function
            if (!e.isEnabled() || type(e).equals("Filler") || hidden.test(e)) continue;
            String at = path + "/" + e.getClass().getSimpleName() + i;
            boolean control = holdsControl(e, parent);
            Rectangle r = rect(e);
            if (r.width <= 2 || r.height <= 2) {
                // squashed to nothing by the layout: a control like that is lost
                if (isControl(e, parent)) out.finds().add(new Find(false, "SIZE" + at, "NO SIZE " + name(e) + " " + box(r)));
                continue;
            }
            if (isControl(e, parent)) out.controls().add(e);
            if (hasText(e)) {
                texts.add(e);
                textPaths.add(at);
            }
            if (control) {
                controls.add(e);
                paths.add(at);
            }
            if (!area.contains(r)) {
                out.finds().add(new Find(!control, "CUT" + at, "CUT " + name(e) + " " + box(r) + " not in " + box(area)));
                // the text of a cut button or input is cut with it: one find is enough
                if (e instanceof EmptyButton || e instanceof CheckBox || e instanceof TextBox) continue;
            }
            // children of a cut element are checked against what is left of it, so the lost buttons get named
            Rectangle visible = area.intersection(r);
            if (e instanceof ListView list) rows(list, r, at, hidden, out);
            else siblings(e.getRenderedChilds(), visible, e, at, hidden, out);
        }
        for (int i = 0; i < controls.size(); i++)
            for (int j = i + 1; j < controls.size(); j++) {
                Rectangle a = rect(controls.get(i)), b = rect(controls.get(j));
                if (a.intersects(b))
                    out.finds().add(new Find(false, "OVERLAP" + paths.get(i) + paths.get(j), "OVERLAP " + name(controls.get(i)) + " "
                            + box(a) + " and " + name(controls.get(j)) + " " + box(b)));
            }
        // a text lying under a clickable sibling (or under the wrapped hint of the order panel) cannot be read
        for (int i = 0; i < texts.size(); i++)
            for (int j = 0; j < elements.size(); j++) {
                GuiElement text = texts.get(i), other = elements.get(j);
                if (other == text || !other.isEnabled() || hidden.test(other)) continue;
                boolean hint = other instanceof InvestmentOrderPanel.Hint h && !h.getText().isEmpty();
                if (!hint && !isControl(other, parent)) continue;
                if (isControl(text, parent)) continue; // two controls are an OVERLAP
                Rectangle a = rect(text), b = rect(other);
                if (a.intersects(b))
                    out.finds().add(new Find(true, "UNDER" + textPaths.get(i) + "/" + j, "TEXT UNDER " + name(text) + " "
                            + box(a) + " lies under " + name(other) + " " + box(b)));
            }
    }

    private static boolean hasText(GuiElement e) {
        return e instanceof Label l && !l.getText().isBlank()
                || e instanceof InvestmentOrderPanel.Hint h && !h.getText().isEmpty();
    }

    /** A scrolling list: its rows may lie outside along the scroll direction only, and one row must fit. */
    private static void rows(ListView list, Rectangle r, String path, Predicate<GuiElement> hidden, Result out) {
        boolean horizontal = list instanceof HorizontalListView;
        List<GuiElement> items = list.getChilds();
        int need = 10;
        for (GuiElement item : items)
            if (item.isEnabled()) {
                need = Math.min(horizontal ? item.getWidth() : item.getHeight(), 20);
                break;
            }
        if ((horizontal ? r.width : r.height) < need)
            out.finds().add(new Find(false, "ROW" + path, "NO ROOM FOR A ROW in " + name(list) + " " + box(r) + ", needs " + need));
        for (int i = 0; i < items.size(); i++) {
            GuiElement item = items.get(i);
            if (!item.isEnabled()) continue;
            if (isControl(item, list)) out.controls().add(item);
            String at = path + "/" + item.getClass().getSimpleName() + i;
            Rectangle row = rect(item);
            boolean cut = horizontal ? row.y < r.y || row.getMaxY() > r.getMaxY() : row.x < r.x || row.getMaxX() > r.getMaxX();
            if (cut)
                out.finds().add(new Find(!holdsControl(item, list), "CUT" + at, "CUT row " + name(item) + " " + box(row) + " not in " + box(r)));
            Rectangle visible = horizontal ? new Rectangle(row.x, r.y, row.width, r.height).intersection(row)
                    : new Rectangle(r.x, row.y, r.width, row.height).intersection(row);
            if (item instanceof ListView inner) rows(inner, row, at, hidden, out);
            else siblings(item.getRenderedChilds(), visible, item, at, hidden, out);
        }
    }

    private static boolean isControl(GuiElement e, GuiElement parent) {
        if (parent instanceof TabElement && e instanceof Label) return true; // a tab title is clicked through the TabElement
        for (Class<?> type = e.getClass(); type != GuiElement.class; type = type.getSuperclass())
            for (var method : type.getDeclaredMethods())
                if (CLICK_METHODS.contains(method.getName())) return true;
        return false;
    }

    private static boolean holdsControl(GuiElement e, GuiElement parent) {
        if (e instanceof ListView || isControl(e, parent)) return true;
        return e.getRenderedChilds().stream().anyMatch(c -> c.isEnabled() && holdsControl(c, e));
    }

    private static Rectangle rect(GuiElement e) {
        return new Rectangle(e.getGlobalPosition().x, e.getGlobalPosition().y, e.getWidth(), e.getHeight());
    }

    private static String box(Rectangle r) {
        return "[" + r.x + "," + r.y + " " + r.width + "x" + r.height + "]";
    }

    /** Class, text and the named elements it sits in. */
    private static String name(GuiElement e) {
        String text = e instanceof Button b ? b.getText()
                : e instanceof Label l ? l.getText()
                : e instanceof CheckBox c ? c.getText()
                : e instanceof TextBox t ? t.getText() : null;
        StringBuilder in = new StringBuilder();
        int named = 0;
        for (GuiElement p = e.getParent(); p != null && named < 2; p = p.getParent()) {
            String type = type(p);
            if (type.equals("Frame") || type.equals("ScrollContainer")) continue;
            in.append(named++ == 0 ? " in " : " < ").append(type);
        }
        return type(e) + (text == null ? "" : " '" + text + "'") + in;
    }

    private static String type(GuiElement e) {
        Class<?> c = e.getClass();
        while (c.isAnonymousClass()) c = c.getSuperclass();
        return c.getSimpleName();
    }
}
