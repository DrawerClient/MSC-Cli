package dev.msc.ui.screen;

import dev.msc.remote.RemoteServerEntry;
import dev.msc.ui.GuiTextField;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 「完成」什么时候该暗着，以及暗着的时候差哪一项 —— 这两件事都在这两个静态判据里，
 * 不靠人手点出来：点一次要起窗口，而判据错一次的代价是一条悄悄写歪的地址落进盘上。
 */
class RemoteServerEditScreenTest {
    @Test
    void emptyFieldsEachGetTheirOwnComplaint() {
        assertEquals("remoteedit.need.name", RemoteServerEditScreen.missingField("", "", "25565"));
        assertEquals("remoteedit.need.address", RemoteServerEditScreen.missingField("别名", "", "25565"));
        assertEquals("remoteedit.need.port", RemoteServerEditScreen.missingField("别名", "127.0.0.1", ""));
        assertEquals("remoteedit.need.port", RemoteServerEditScreen.missingField("别名", "127.0.0.1", "70000"));
        assertEquals("remoteedit.need.port", RemoteServerEditScreen.missingField("别名", "127.0.0.1", "abc"));
        assertEquals("remoteedit.need.spaces", RemoteServerEditScreen.missingField("别名", "a b", "25565"));
    }

    /** 三项齐了才放行；端口写进地址里也算齐（那时候端口栏根本没收起来）。 */
    @Test
    void acceptsBothPlacesForThePort() {
        assertNull(RemoteServerEditScreen.missingField("别名", "127.0.0.1", "25599"));
        assertNull(RemoteServerEditScreen.missingField("别名", "mc.example.org:25600", "25565"));
        assertNull(RemoteServerEditScreen.missingField("别名", "[::1]:25565", ""));
        assertEquals("remoteedit.need.port", RemoteServerEditScreen.missingField("别名", "mc.example.org:", "25565"));
    }

    /** 地址里带冒号时，端口归地址管：端口栏那一串再说什么也不算。 */
    @Test
    void embeddedPortWinsOverThePortField() {
        RemoteServerEntry.Address both = RemoteServerEditScreen.combined("mc.example.org:25600", "1");
        assertEquals("mc.example.org", both.host());
        assertEquals(25600, both.port());

        RemoteServerEntry.Address split = RemoteServerEditScreen.combined("mc.example.org", "25600");
        assertEquals("mc.example.org", split.host());
        assertEquals(25600, split.port());
    }

    /**
     * 全角标点当场丢掉，并且数得出来：{@code ：} 和 {@code :} 在屏幕上几乎一样，
     * 让它进地址就等于让用户对着一台「连不上」的服务器猜是谁的错。
     */
    @Test
    void rejectsFullWidthPunctuationOnBothInputPaths() {
        GuiTextField host = new GuiTextField(0, 0, 200, "").rejectsFullWidth();
        host.setFocused(true);
        for (char c : "mc：example．org".toCharArray()) {
            host.charTyped(c);
        }
        assertEquals("mcexampleorg", host.value());
        assertEquals(2, host.fullWidthDrops());

        // 粘贴走的是另一条路（窗口读剪贴板后塞给当前焦点栏），过滤器得挂在同一处
        GuiTextField pasted = new GuiTextField(0, 0, 200, "").rejectsFullWidth();
        pasted.setFocused(true);
        GuiTextField.insertIntoFocused("１２３：abc def");
        assertEquals("abc def", pasted.value());
        assertEquals(4, pasted.fullWidthDrops(), "全角 1、2、3 与全角冒号各算一次");
    }

    /** 端口栏只吃数字：全角数字与非数字都进不去，粘进来的一整段也只留下数字。 */
    @Test
    void portFieldTakesDigitsOnly() {
        GuiTextField port = new GuiTextField(0, 0, 200, "").onlyDigits();
        port.setFocused(true);
        for (char c : "2５5a6".toCharArray()) {
            port.charTyped(c);
        }
        assertEquals("256", port.value());
        GuiTextField.insertIntoFocused("5:255");
        assertEquals("2565255", port.value());
    }
}
