# Widget API Quick Reference

All coordinates, widths, and heights are logical pixels.

## Screen

```java
protected void init()
public void render(GuiGraphics g, int mouseX, int mouseY, double seconds)
public boolean mouseClicked(int mouseX, int mouseY, int button)
public boolean mouseDragged(int mouseX, int mouseY, int button)
public boolean mouseReleased(int mouseX, int mouseY, int button)
public boolean mouseScrolled(int mouseX, int mouseY, double amount)
public boolean keyPressed(int key)
public boolean keyChar(char value)
protected void renderDirtBackground(GuiGraphics g)
protected void notice(String text)
protected void noticeWarn(String text)
protected void renderNotices(GuiGraphics g, double seconds)
```

`Screen.show()` and `Screen.resize()` call `init()`. Build layout and load textures there.

## GuiButton

Constants: `FULL_WIDTH=200`, `HALF_WIDTH=98`, `HEIGHT=20`.

```java
GuiButton(int x, int y, int width, String label, Runnable action)
GuiButton(int x, int y, int width, int height, String label, Runnable action)
GuiButton setTooltip(String text)
GuiButton setDangerTooltip(String text)
GuiButton setLabelColor(int argb)
GuiButton setEnabled(boolean value)
GuiButton setVisible(boolean value)
GuiButton setIcon(String logicalTexturePath)
GuiButton setBounds(int x, int y, int width)
boolean click(int mx, int my)
boolean contains(int mx, int my)
```

## GuiTextField

```java
GuiTextField(int x, int y, int width, String initial)
GuiTextField password()
GuiTextField transparentChrome()
GuiTextField setBounds(int x, int y, int width)
void onSubmit(Runnable action)
String value()
void setValue(String value)
boolean click(int mx, int my)
boolean keyPressed(int key)
void charTyped(char value)
boolean focused()
```

## GuiSlider

```java
GuiSlider(String label, double min, double max, double step, double initial,
          java.util.function.DoubleFunction<String> formatter,
          java.util.function.DoubleConsumer onChange)
GuiSlider setTooltip(String text)
GuiSlider setBounds(int x, int y, int width)
```

## ScrollArea

```java
void layout(int left, int top, int width, int height, int rowHeight)
void setRows(int rows)
int first()
int visibleRows()
boolean press(int mx, int my)
void drag(int my)
void release()
void scroll(double amount)
void render(GuiGraphics g, int mx, int my)
```

## RowBlock

```java
void clear()
void full(RowWidget widget)
void wide(RowWidget widget)
void layout(int left, int top, int width, int maxHeight)
boolean click(int mx, int my, int button)
boolean keyPressed(int key)
boolean keyChar(char value)
void wheel(int mouseY, double amount)
```

## GuiGraphics

```java
void fill(int x, int y, int w, int h, int argb)
void outline(int x, int y, int w, int h, int argb)
void text(String text, int x, int y, int argb)
void textShadow(String text, int x, int y, int argb)
void textCentered(String text, int centerX, int y, int size, int argb, boolean shadow)
void sprite(Sprite sprite, int x, int y, int w, int h)
void sprite(Sprite sprite, int x, int y, int w, int h,
            int u, int v, int regionW, int regionH)
int textWidth(String text)
int textWidth(String text, int size)
String fit(String text, int maxWidth)
void scissor(int x, int y, int w, int h)
void endScissor()
```

## UiColors

```text
WHITE          §f
TEXT           #E0E0E0
DIM            §7
DIMMER         #909090
WARNING        §c
GREEN          §a
HINT           §e
GOLD           §6
HOVER_TEXT     #FFFFA0
PLUGIN_BLUE    #9FE8FF
LOG_TEXT       #C8C8C8
ROW_SELECTED   #2A6E9E
ROW_SELECTED_EDGE #6FB6E8
ROW_IDLE       #1D1D1D
EDGE           #3A3A3A
PANEL          #80000000
LOG_PANEL      #C0000000
```

## Input routing

```java
@Override
public boolean keyPressed(int key) {
    return field.keyPressed(key);
}

@Override
public boolean keyChar(char value) {
    if (field.focused()) {
        field.charTyped(value);
        return true;
    }
    return false;
}
```

For multiple fields, check each field's `focused()` or use `RowBlock.keyPressed/keyChar`.
