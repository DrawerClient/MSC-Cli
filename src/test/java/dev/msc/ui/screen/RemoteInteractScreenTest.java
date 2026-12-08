package dev.msc.ui.screen;

import dev.msc.ui.GuiTextField;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 交互面按下按钮之前的两道判据：数字栏能不能收负号，以及没收齐时该不该一个包都不发。
 * 这两件事都不靠手点 —— 点一次要起窗口，而判据错一次的代价是一发打到 (0,0,0) 的真包落上线。
 */
class RemoteInteractScreenTest {
    @Test
    void integerFieldsTakeALeadingMinusOnly() {
        GuiTextField coordinate = new GuiTextField(0, 0, 60, "").onlyIntegers();
        coordinate.setFocused(true);
        for (char c : "-7a-9".toCharArray()) {
            coordinate.charTyped(c);
        }
        // 第二个负号不在行首，字母压根不是数：两者都进不去
        assertEquals("-79", coordinate.value());

        // 粘贴走的是另一条路（窗口读剪贴板后塞给当前焦点栏），判据要在同一处
        GuiTextField.insertIntoFocused("2-3");
        assertEquals("-7923", coordinate.value(), "光标不在行首时粘贴的负号不算数");
    }

    /** 容器号、槽、按钮线上是非负 varint，负号进不去才是对的。 */
    @Test
    void digitFieldsStillRefuseTheMinus() {
        GuiTextField slot = new GuiTextField(0, 0, 60, "").onlyDigits();
        slot.setFocused(true);
        for (char c : "-3".toCharArray()) {
            slot.charTyped(c);
        }
        assertEquals("3", slot.value());
    }

    @Test
    void parsesWhatCountsAsUnfilled() {
        assertNull(RemoteInteractScreen.parseInteger(null));
        assertNull(RemoteInteractScreen.parseInteger("   "));
        assertNull(RemoteInteractScreen.parseInteger("-"), "光一个负号还是没填");
        assertNull(RemoteInteractScreen.parseInteger("1.5"));
        assertEquals(-7, RemoteInteractScreen.parseInteger(" -7 "));
        assertEquals(0, RemoteInteractScreen.parseInteger("0"));
    }

    /** 缺哪几栏就说哪几栏，齐了才放行 —— 不拿 0 凑一发。 */
    @Test
    void unfilledFieldsBlockThePacketAndNameThemselves() {
        RemoteInteractScreen.Numbers numbers = new RemoteInteractScreen.Numbers();
        numbers.read("X", new GuiTextField(0, 0, 60, ""));
        numbers.read("Y", new GuiTextField(0, 0, 60, "不是数"));
        numbers.read("Z", new GuiTextField(0, 0, 60, "-7"));
        String refuse = numbers.refuse();
        assertTrue(refuse != null && refuse.contains("X") && refuse.contains("Y"), "实际 = " + refuse);
        assertTrue(refuse.indexOf("Z") < 0, "填了的那一栏不该被点名，实际 = " + refuse);
    }

    @Test
    void completeFieldsLetThePacketThrough() {
        RemoteInteractScreen.Numbers numbers = new RemoteInteractScreen.Numbers();
        assertEquals(-7, numbers.read("X", new GuiTextField(0, 0, 60, "-7")));
        assertEquals(64, numbers.read("Y", new GuiTextField(0, 0, 60, "64")));
        assertNull(numbers.refuse());
    }
}
