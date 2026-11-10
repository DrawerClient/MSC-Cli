# Source Map

When applying this skill inside `D:\MSC`, read these files before editing:

| Need | File |
|---|---|
| Colors | `src/main/java/dev/msc/ui/UiColors.java` |
| Screen lifecycle / notices / tooltips | `src/main/java/dev/msc/ui/Screen.java` |
| Button states / icon / tooltip | `src/main/java/dev/msc/ui/GuiButton.java` |
| Text input / password / clipboard | `src/main/java/dev/msc/ui/GuiTextField.java` |
| Slider | `src/main/java/dev/msc/ui/GuiSlider.java` |
| Scrolling list | `src/main/java/dev/msc/ui/ScrollArea.java` |
| Form rows | `src/main/java/dev/msc/ui/RowBlock.java`, `RowLabel.java`, `RowWidget.java` |
| Drawing primitives | `src/main/java/dev/msc/ui/GuiGraphics.java` |
| Textures / fallback paths | `src/main/java/dev/msc/ui/UiTextures.java`, `MinecraftAssets.java` |
| Window title / icon / input callbacks | `src/main/java/dev/msc/ui/Window.java` |
| Window icon asset | `src/main/resources/msc/msc.png` |
| Existing list/manager example | `src/main/java/dev/msc/ui/screen/RemoteServerListScreen.java` |
| Existing two-pane manager example | `src/main/java/dev/msc/ui/screen/RoomManagementScreen.java` |
| Existing form example | `src/main/java/dev/msc/ui/screen/LoginOptionsScreen.java` |
| Existing list + preview example | `src/main/java/dev/msc/ui/screen/CapeScreen.java` |
| Existing 4x2 action grid | `src/main/java/dev/msc/ui/screen/RemoteTelemetryScreen.java` |

Compile check:

```powershell
$env:JAVA_HOME='C:\Users\Keri.KERINIA\.jdks\ms-21.0.10'
.\gradlew.bat --offline --no-daemon build
```

Run:

```powershell
.\gradlew.bat --offline --no-daemon run
```
