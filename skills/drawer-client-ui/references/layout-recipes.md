# Layout Recipes

## Standard page

```text
title centerX=width/2 y=8 size=8
content left=8
content right=width-8
bottom action row y=height-26 height=20
```

## Form row

```text
labelX = 8
fieldX = 72                 // or enough for the longest label
fieldW = rightEdge - fieldX
rowH = 20
rowGap = 4
```

Labels are drawn at `fieldY + 5`; fields keep their own 20 px height.

## Two-column manager

```text
margin = 8
left = margin
top = 24
leftWidth = max(180, (width - 24) * 3 / 5)
rightX = left + leftWidth + 8
rightWidth = width - rightX - margin
panelBottom = height - 32
listHeight = panelBottom - top

search: x=left y=top w=leftWidth h=20
list:   x=left y=top+20 w=leftWidth h=listHeight-20 rowH=18
```

- Search and list share the exact same x/width.
- Draw the panel outline around `left..left+leftWidth`, `top..top+listHeight`.
- Selected row fill: `ROW_SELECTED`; selected text: `WHITE`.
- Row content starts at `left+3` (head) and `left+19` (text).

## Right-side details/actions

```text
name      at (rightX+4, top+6)
uuid      at (rightX+4, top+18)
source    at (rightX+4, top+30)
buttons   start at (rightX+4, top+48), 72x20, 2 columns, 4 px gap
warning   at (rightX+4, top+146) if read-only
```

Shorten text with `graphics.fit(text, rightWidth - 8)`.

## Four-by-two action grid

```text
buttonW = 98
buttonH = 20
gap = 2
rowW = buttonW * 4 + gap * 3
x0 = (width - rowW) / 2
top y = height - 50
bottom y = height - 26
columns: x0 + i * (buttonW + gap)
```

- All eight buttons are identical.
- Top row: primary page actions.
- Bottom row: navigation + management + placeholders.
- A right-aligned single Back button uses `x = width - 8 - 80`, width 80.

## Scroll list

```java
scroll.layout(left, top, width, height, 18);
scroll.setRows(items.size());
graphics.fill(left, top, width, height, 0xC8000000);
graphics.outline(left, top, width, height, UiColors.EDGE);

int first = scroll.first();
for (int i = 0; i < scroll.visibleRows() && first + i < items.size(); i++) {
    int row = first + i;
    int y = top + i * 18;
    if (row == selected) {
        graphics.fill(left + 1, y, width - 12, 17, UiColors.ROW_SELECTED);
    }
    graphics.text(graphics.fit(items.get(row), width - 20), left + 5, y + 5,
            row == selected ? UiColors.WHITE : UiColors.TEXT);
}
scroll.render(graphics, mouseX, mouseY);
```

Hit test:

```java
int row = scroll.first() + (mouseY - top) / 18;
if (row >= 0 && row < items.size()) selected = row;
```

## Search + list

- Search field is a real `GuiTextField`, not a fake label.
- Filter before `setRows` and before hit testing.
- Keep `selected` bounded after filtering.
- If async data arrives, store it in a `volatile List` and copy before rendering.

## Texture-backed row

```java
Sprite head = headFor(player); // may be null while loading
if (head != null) {
    graphics.sprite(head, x + 3, y + 3, 12, 12, 8, 8, 8, 8);
}
graphics.text(graphics.fit(name + "  " + uuid, width - 24), x + 19, y + 5,
        selected ? UiColors.WHITE : UiColors.TEXT);
```

Load textures on the render thread, not the async download thread.

## Confirm destructive action

```java
window.push(new ConfirmScreen(
    Lang.t("confirm.title"),
    Lang.t("confirm.body"),
    Lang.t("confirm.yes"),
    () -> performDestructiveAction()));
```

Use `setDangerTooltip` on the entry button and a red confirm label.
