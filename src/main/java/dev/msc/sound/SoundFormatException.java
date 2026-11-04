package dev.msc.sound;

/** 这个文件播不了：原因写清楚，界面按类目原样报出来，不当「没有这个文件」混过去。 */
public final class SoundFormatException extends RuntimeException {
    public SoundFormatException(String message) {
        super(message);
    }
}
