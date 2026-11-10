---
name: drawer-client-ui
description: Reuse the Drawer Client / MSC immediate-mode Minecraft-style UI language and widget APIs. Use when adding or editing a screen, panel, list, form, button row, tooltip, or texture-backed control in a Java LWJGL Minecraft client with the dev.msc.ui widget set.
---

# Drawer Client UI Skill

Use this skill when building screens in the `D:\MSC` Java 21 + LWJGL client (or a compatible copy of the `dev.msc.ui` package).

## Design language

- Logical pixels only. `Screen` receives logical `width`/`height`; mouse coordinates are already scaled.
- Controls are 20 logical pixels high unless there is a deliberate reason.
- Button widths: `GuiButton.HALF_WIDTH` (98), `GuiButton.FULL_WIDTH` (200), or an explicit grid width.
- Dirt/panorama background first, then translucent black panels, then controls, then notices/tooltips.
- Minecraft vanilla palette; never invent near-duplicate colors:
  - `WHITE 0xFFFFFFFF`
  - `TEXT 0xFFE0E0E0`
  - `DIM 0xFFA0A0A0`
  - `WARNING 0xFFFF5555` (§c)
  - `GREEN 0xFF55FF55` (§a)
  - `HINT 0xFFFFFF55` (§e)
  - `GOLD 0xFFFFAA00` (§6)
  - `ROW_SELECTED 0xFF2A6E9E`
  - `EDGE 0xFF3A3A3A`
  - `PANEL 0x80000000`
- Left/right margins normally 8 px. Adjacent action buttons use 2–4 px gaps.
- Titles: centered, 8 px font size, white, shadow.
- Helper text/status: `HINT`; warnings: `WARNING`; success: `GREEN`.
- Use `graphics.fit(text, width)` for any text that can grow; never let labels overlap controls.
- Rows: 18 px for player/server lists; 14–16 px for compact lists; 20 px for form rows.

## Screen skeleton

```java
package dev.msc.ui.screen;

import dev.msc.i18n.Lang;
import dev.msc.ui.*;

public final class ExampleScreen extends Screen {
    private GuiButton back;
    private GuiTextField name;

    @Override
    protected void init() {
        name = new GuiTextField(8, 32, Math.max(120, width - 16), "");
        back = new GuiButton(width - 8 - 80, height - 26, 80, Lang.t("common.back"),
                () -> window.pop());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(g);
        g.textCentered(Lang.t("example.title"), width / 2, 8, 8, UiColors.WHITE, true);
        name.render(g, seconds);
        back.render(g, mouseX, mouseY);
        renderNotices(g, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (name.click(mouseX, mouseY)) return true;
        return back.click(mouseX, mouseY);
    }

    @Override
    public boolean keyPressed(int key) {
        return name.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        if (name.focused()) {
            name.charTyped(value);
            return true;
        }
        return false;
    }
}
```

## Widget reference

### `GuiButton`

```java
new GuiButton(x, y, width, label, action)
new GuiButton(x, y, width, height, label, action)
button.setTooltip(text)        // hover-only
button.setDangerTooltip(text)  // red tooltip for destructive actions
button.setLabelColor(UiColors.WARNING)
button.setEnabled(false)
button.setVisible(false)
button.setIcon("textures/gui/icon.png")
button.setBounds(x, y, width)  // 3 args; height stays as constructed
```

- One button = one action. Do not parse button labels for behavior.
- Destructive actions use `setDangerTooltip`.
- Disable (not hide) unavailable actions so layout stays stable.

### `GuiTextField`

```java
new GuiTextField(x, y, width, initialText)
field.onSubmit(this::submit)
field.password()           // '*' mask
field.transparentChrome()  // chat-style, no dark box
field.setBounds(x, y, width)
field.value()
field.setValue("...")
boolean field.click(mx, my)
boolean field.keyPressed(key)
void field.charTyped(ch)   // returns void
boolean field.focused()
```

- Route keyboard input explicitly: `keyPressed` returns boolean; `charTyped` returns void.
- Only one field should normally accept text; check `field.focused()`.

### `GuiSlider`

```java
new GuiSlider(label, min, max, step, initial, valueFormatter, consumer)
slider.setTooltip(text)
slider.setBounds(x, y, width)
```

### `ScrollArea`

```java
scroll.layout(left, top, width, height, rowHeight);
scroll.setRows(n);
int first = scroll.first();
int visible = scroll.visibleRows();
boolean scroll.press(mx, my);
scroll.drag(my);
scroll.release();
scroll.scroll(amount);
scroll.render(g, mx, my);
```

- Draw the panel before the rows, draw scrollbar after rows.
- Selection index is `scroll.first() + (mouseY - listTop) / rowHeight`.
- Clamp it against the filtered list size.

### `RowBlock`

Use for settings/forms where rows are full-width or label+control pairs.

```java
rows.clear();
rows.full(new RowLabel(text, UiColors.DIM));
rows.full(field);
rows.wide(button);
rows.layout(left, top, width, height);
rows.click(mx, my, button);
rows.keyPressed(key);
rows.keyChar(ch);
```

- `rows.full(widget)` = one full-width row.
- `rows.wide(button)` = button row with standard option width.
- Clear/rebuild `rows` in `init()` after a mode change.
- If a screen uses multiple fields, route through `rows.keyPressed/keyChar`, not one `activeField`.

### `GuiGraphics`

```java
g.fill(x, y, w, h, argb)
g.outline(x, y, w, h, argb)
g.text(text, x, y, argb)
g.textShadow(text, x, y, argb)
g.textCentered(text, centerX, y, size, argb, shadow)
g.sprite(sprite, x, y, w, h)
g.sprite(sprite, x, y, w, h, u, v, regionW, regionH)
g.fit(text, maxWidth)
g.scissor(x, y, w, h)
g.endScissor()
```

- Draw scissor-wrapped list rows inside the panel bounds.
- Player heads: draw 8×8 face UV from a 64×64 skin: `sprite(skin, x, y, 12, 12, 8, 8, 8, 8)`.

## Layout recipes

### Two-column manager

```text
margin = 8
leftWidth = max(180, (width - 24) * 3 / 5)
rightX = left + leftWidth + 8
rightWidth = width - rightX - 8
search field: left, top, leftWidth, 20
list: left, top + 20, leftWidth, panelBottom - top - 20
right panel: rightX, top, rightWidth, panelBottom - top
```

- Search field and list share exactly the same left/width; no gap.
- Right panel action buttons use a 2-column grid with 4 px gap.
- Put a read-only warning below the action grid, not over it.

### Four-by-two action row

```text
button = 98
gap = 2
rowWidth = button * 4 + gap * 3
left = (width - rowWidth) / 2
top row y = height - 50
bottom row y = height - 26
```

All eight buttons must be identical size. The last control in a row aligns to `width - 8 - button`.

### Modal/confirm

- Never execute `ban`, `kick`, delete, or quit immediately from a destructive button.
- Push a `ConfirmScreen` with an explicit red confirm label.
- Success feedback: `notice`, failure: `noticeWarn`.

## Textures and assets

- Asset root: `/minecraft/assets/`; old root `/msc/` is a fallback only.
- UI texture paths are logical, e.g. `textures/gui/icons.png`.
- Use `UiTextures.texture(path)` / `TextureLoader`; do not load files ad hoc.
- Window icon: `/msc/msc.png`.
- Never construct OpenGL textures off the render thread.

## Pitfalls

- `GuiButton.setBounds` / `GuiTextField.setBounds` take 3 args, not 4.
- `charTyped` returns `void`; `keyPressed` returns `boolean`.
- Row widgets only get keyboard input through an explicit route.
- A button with `null` action still renders, but clicking does nothing; use `setEnabled(false)` for placeholders.
- Do not put `@Override` on `GuiTextField.keyChar` when targeting the standalone `MSC-GUI` widget set; it is not in older `RowWidget` versions.
- Rebuild widgets in `init()`; `resize()` calls `init()`.
- Call `renderNotices` last so notices/tooltips stay above controls.
- Keep labels out of input boxes: use a fixed label column and start fields after it.
- For lists backed by asynchronous data, use a `volatile List`, copy before rendering, and avoid decoding textures on the worker thread.

## References

- `references/widgets.md` — compact API signatures and wiring rules.
- `references/layout-recipes.md` — copyable panel/list/grid layouts.
