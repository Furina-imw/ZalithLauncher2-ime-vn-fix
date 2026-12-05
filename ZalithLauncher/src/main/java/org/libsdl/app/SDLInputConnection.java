/*
 * This file is part of SDL3 android-project java code.
 * Licensed under the zlib license: https://www.libsdl.org/license.php
 */

package org.libsdl.app;

import androidx.annotation.Keep;

import android.text.Editable;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.widget.EditText;

import com.movtery.zalithlauncher.game.sdl.SdlBridge;

@Keep
class SDLInputConnection extends BaseInputConnection
{
    protected EditText mEditText;
    protected String mCommittedText = "";
    private static final String TAG = "SDLInputConn";

    /** true：只在文本确认后才发给游戏（输入时看不到未确认的字，但最稳）；false：实时显示 */
    private static final boolean BUFFER_COMPOSING = false;

    SDLInputConnection(View targetView, boolean fullEditor) {
        super(targetView, fullEditor);
        mEditText = new EditText(SDL.getContext());
    }

    @Override
    public Editable getEditable() {
        return mEditText.getEditableText();
    }

    @Override
    public boolean sendKeyEvent(KeyEvent event) {
        /*
         * This used to handle the keycodes from soft keyboard (and IME-translated input from hardkeyboard)
         * However, as of Ice Cream Sandwich and later, almost all soft keyboard doesn't generate key presses
         * and so we need to generate them ourselves in commitText.  To avoid duplicates on the handful of keys
         * that still do, we empty this out.
         */

        /*
         * Return DOES still generate a key event, however.  So rather than using it as the 'click a button' key
         * as we do with physical keyboards, let's just use it to hide the keyboard.
         */

//        if (event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
//            if (SDLActivity.onNativeSoftReturnKey()) {
//                return true;
//            }
//        }
//
//        return super.sendKeyEvent(event);
        //输入法合成的文本事件不代表游戏按键，Ctrl 组合键仍需保留按键转发
        if ((event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) != 0 && SDLActivity.isTextInputEvent(event)) {
            return true;
        }
        if(KeyEvent.ACTION_DOWN == event.getAction()){
            SDLActivity.onNativeKeyDown(event.getKeyCode());
        } else SDLActivity.onNativeKeyUp(event.getKeyCode());
        return true;
    }

    @Override
    public boolean commitText(CharSequence text, int newCursorPosition) {
        Log.w(TAG, "commitText(\"" + text + "\", " + newCursorPosition + ")");
        if (!super.commitText(text, newCursorPosition)) {
            return false;
        }
        updateText();
        return true;
    }

    @Override
    public boolean setComposingText(CharSequence text, int newCursorPosition) {
        Log.w(TAG, "setComposingText(\"" + text + "\", " + newCursorPosition + ")");
        if (!super.setComposingText(text, newCursorPosition)) {
            return false;
        }
        updateText();
        return true;
    }

    // Gboard 把一次修改拆成多个调用（删除 + 提交 + 重设合成区），并包在 begin/endBatchEdit 里。
    // 若每个调用都立刻"退格 + 重打"，游戏会收到中间态，输入框内容就会错位；
    // 因此批处理期间只改本地 Editable，批处理结束后再一次性与游戏同步。
    private int mBatchDepth = 0;
    private boolean mBatchDirty = false;

    @Override
    public boolean beginBatchEdit() {
        mBatchDepth++;
        return super.beginBatchEdit();
    }

    @Override
    public boolean endBatchEdit() {
        boolean result = super.endBatchEdit();
        if (mBatchDepth > 0) mBatchDepth--;
        if (mBatchDepth == 0 && mBatchDirty) {
            mBatchDirty = false;
            updateText();
        }
        return result;
    }

    @Override
    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        // Workaround to capture backspace key. Ref: http://stackoverflow.com/questions>/14560344/android-backspace-in-webview-baseinputconnection
        // and https://bugzilla.libsdl.org/show_bug.cgi?id=2265
        Log.w(TAG, "deleteSurroundingText(" + beforeLength + ", " + afterLength + ")");
        final Editable content = getEditable();
        final int lengthBefore = content == null ? 0 : content.length();

        // 必须同步修改本地 Editable，否则它与游戏输入框内容会逐渐失配，
        // 之后 updateText 的差量计算（退格数量/重打内容）就会全部错位
        if (!super.deleteSurroundingText(beforeLength, afterLength)) {
            return false;
        }
        final int removed = lengthBefore - (content == null ? 0 : content.length());
        updateText();

        // 本地 Editable 里没有的字符（游戏输入框里原有的文本）仍需要退格键去删除
        if (beforeLength > 0 && afterLength == 0 && isNativeChannelOpen()) {
            for (int extra = beforeLength - removed; extra > 0; extra--) {
                nativeGenerateScancodeForUnichar('\b');
            }
        }
        return true;
    }

    /**
     * 已"落定"的文本：去掉仍处于合成状态（带下划线、尚未确认）的部分。
     * 合成文本在 Telex/VNI 等输入法下会被反复改写（may -> máy -> mảy），
     * 若逐次以"退格 + 重打"同步给游戏，SDL3 下按键事件与文本事件互相错位，
     * 就会出现字符乱跳。因此只把已确认的文本发给游戏。
     */
    protected String getSettledText() {
        final Editable content = getEditable();
        if (content == null) {
            return "";
        }
        String text = content.toString();
        if (!BUFFER_COMPOSING) {
            return text;
        }
        int start = getComposingSpanStart(content);
        int end = getComposingSpanEnd(content);
        if (start < 0 || end < 0 || start == end) {
            return text;
        }
        int a = Math.max(0, Math.min(start, end));
        int b = Math.min(text.length(), Math.max(start, end));
        return text.substring(0, a) + text.substring(b);
    }

    private static boolean isNativeChannelOpen() {
        return !SdlBridge.getSdlEnabled() || SdlBridge.isNativeTextInputActive();
    }

    protected void updateText() {
        if (mBatchDepth > 0) {
            mBatchDirty = true;
            return;
        }
        final Editable content = getEditable();
        if (content == null) {
            return;
        }
        // SDL 的 nativeCommitText 在文本输入通道关闭时会静默丢弃文本，
        // 而退格键事件照常送达：若此时仍推进 mCommittedText，就会"只删不补"，
        // 本地记录与游戏输入框永久失配。通道关闭时不发送也不推进，待通道恢复后按差量补发。
        if (!isNativeChannelOpen()) {
            Log.w(TAG, "text input channel inactive, update deferred");
            return;
        }

        String text = getSettledText();
        Log.w(TAG, "updateText sent=\"" + mCommittedText + "\" -> now=\"" + text + "\"");
        int compareLength = Math.min(text.length(), mCommittedText.length());
        int matchLength, offset;

        /* Backspace over characters that are no longer in the string */
        for (matchLength = 0; matchLength < compareLength; ) {
            int codePoint = mCommittedText.codePointAt(matchLength);
            if (codePoint != text.codePointAt(matchLength)) {
                break;
            }
            matchLength += Character.charCount(codePoint);
        }
        /* FIXME: This doesn't handle graphemes, like '🌬️' */
        for (offset = matchLength; offset < mCommittedText.length(); ) {
            int codePoint = mCommittedText.codePointAt(offset);
            nativeGenerateScancodeForUnichar('\b');
            offset += Character.charCount(codePoint);
        }

        Log.w(TAG, "diff: keep=" + matchLength + " backspaces=" + (mCommittedText.codePointCount(matchLength, mCommittedText.length()))
                + " commit=\"" + (matchLength < text.length() ? text.substring(matchLength) : "") + "\"");
        if (matchLength < text.length()) {
            String pendingText = text.subSequence(matchLength, text.length()).toString();
            if (!SDLActivity.dispatchingKeyEvent()) {
                //不为输入法提交的文本合成扫描码按键事件：文本经 nativeCommitText
                //以 SDL_EVENT_TEXT_INPUT 进入游戏，合成按键只会误触游戏绑定
                for (offset = 0; offset < pendingText.length(); ) {
                    int codePoint = pendingText.codePointAt(offset);
                    if (codePoint == '\n') {
                        if (SDLActivity.onNativeSoftReturnKey()) {
                            return;
                        }
                    }
                    offset += Character.charCount(codePoint);
                }
            }
            SDLInputConnection.nativeCommitText(pendingText, 0);
        }
        mCommittedText = text;
    }

    public static native void nativeCommitText(String text, int newCursorPosition);

    public static native void nativeGenerateScancodeForUnichar(char c);
}

