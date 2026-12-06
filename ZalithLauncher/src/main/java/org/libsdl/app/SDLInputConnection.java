/*
 * This file is part of SDL3 android-project java code.
 * Licensed under the zlib license: https://www.libsdl.org/license.php
 */

package org.libsdl.app;

import androidx.annotation.Keep;

import android.content.Context;
import android.text.Editable;
import android.text.Selection;
import android.text.TextWatcher;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import com.movtery.zalithlauncher.game.sdl.SdlBridge;

@Keep
class SDLInputConnection extends BaseInputConnection
{
    protected EditText mEditText;
    private final View mView;
    protected String mCommittedText = "";
    private static final String TAG = "SDLInputConn";
    /** 调试日志开关：true 时在 logcat（W 级别）逐条输出输入法调用与差量同步过程 */
    private static final boolean DEBUG = true;

    /** true：只在文本确认后才发给游戏（输入时看不到未确认的字，但最稳）；false：实时显示 */
    private static final boolean BUFFER_COMPOSING = false;

    SDLInputConnection(View targetView, boolean fullEditor) {
        super(targetView, fullEditor);
        mView = targetView;
        mEditText = new EditText(SDL.getContext());
        // 统一入口：Editable 是唯一的事实来源。无论输入法通过哪条路径（含未被 override 的）改动文本，
        // 都在这里触发与游戏的差量同步；批处理期间 updateText 会自行延后。
        mEditText.getEditableText().addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { updateText(); }
        });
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
        if (DEBUG) Log.w(TAG, "sendKeyEvent(" + event + ")" + dumpState());
        // Gboard 有时用按键事件发送空格，被忽略会导致空格丢失、Gboard 状态错乱：改走 commitText。
        if ((event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) != 0
                && event.getKeyCode() == KeyEvent.KEYCODE_SPACE) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) return commitText(" ", 1);
            return true;
        }
        // 软键盘的退格同样走本地 Editable，保持与输入法一致
        if ((event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) != 0
                && event.getKeyCode() == KeyEvent.KEYCODE_DEL) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) return deleteSurroundingText(1, 0);
            return true;
        }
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
        if (DEBUG) Log.w(TAG, "commitText(\"" + text + "\", " + newCursorPosition + ")" + dumpState());
        // Gboard 重启输入会话后，会 setSelection(0,0) 再把整段文字重新 commit 一遍（回声），
        // 游戏光标始终在末尾，这里直接丢弃，避免文字重复、Gboard 状态错乱。
        Editable cur = getEditable();
        if (cur != null && text != null && text.length() > 1
                && cur.length() == text.length() && cur.toString().contentEquals(text)) {
            Selection.setSelection(cur, cur.length());
            notifyImeSelection();
            return true;
        }
        if (!super.commitText(text, newCursorPosition)) {
            return false;
        }
        updateText();
        notifyImeSelection();
        return true;
    }

    @Override
    public boolean setComposingText(CharSequence text, int newCursorPosition) {
        if (DEBUG) Log.w(TAG, "setComposingText(\"" + text + "\", " + newCursorPosition + ")" + dumpState());
        if (!super.setComposingText(text, newCursorPosition)) {
            return false;
        }
        updateText();
        notifyImeSelection();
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
        if (mBatchDepth == 0) {
            if (mBatchDirty) {
                mBatchDirty = false;
                updateText();
            }
            notifyImeSelection();
        }
        return result;
    }

    @Override
    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        // Workaround to capture backspace key. Ref: http://stackoverflow.com/questions>/14560344/android-backspace-in-webview-baseinputconnection
        // and https://bugzilla.libsdl.org/show_bug.cgi?id=2265
        if (DEBUG) Log.w(TAG, "deleteSurroundingText(" + beforeLength + ", " + afterLength + ")" + dumpState());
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
        notifyImeSelection();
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

    // ===== 其余会修改文本/光标的入口：全部记录日志，并在修改后与游戏同步 =====
    // Gboard 会用 deleteSurroundingTextInCodePoints / replaceText 改写前面的词，
    // BaseInputConnection 对这些方法直接改 Editable，不会经过上面的 override，
    // 以致 mCommittedText 与游戏输入框之间出现无人察觉的失配。

    @Override
    public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
        if (DEBUG) Log.w(TAG, "deleteSurroundingTextInCodePoints(" + beforeLength + ", " + afterLength + ")" + dumpState());
        boolean r = super.deleteSurroundingTextInCodePoints(beforeLength, afterLength);
        updateText();
        notifyImeSelection();
        return r;
    }

    // API 34 的 InputConnection.replaceText；不加 @Override，低版本/签名不符时静默不生效而不是编译失败
    public boolean replaceText(int start, int end, CharSequence text, int newCursorPosition,
                               android.view.inputmethod.TextAttribute textAttribute) {
        if (DEBUG) Log.w(TAG, "replaceText(" + start + ", " + end + ", \"" + text + "\", " + newCursorPosition + ")" + dumpState());
        boolean r = super.replaceText(start, end, text, newCursorPosition, textAttribute);
        updateText();
        notifyImeSelection();
        return r;
    }

    @Override
    public boolean setComposingRegion(int start, int end) {
        if (DEBUG) Log.w(TAG, "setComposingRegion(" + start + ", " + end + ")" + dumpState());
        boolean r = super.setComposingRegion(start, end);
        updateText();
        notifyImeSelection();
        return r;
    }

    @Override
    public boolean setSelection(int start, int end) {
        if (DEBUG) Log.w(TAG, "setSelection(" + start + ", " + end + ")" + dumpState());
        // 游戏里的光标不能移动，始终固定在末尾；忽略 IME 的移动请求，只回报真实位置。
        Editable cur = getEditable();
        if (cur != null) Selection.setSelection(cur, cur.length());
        notifyImeSelection();
        return true;
    }

    @Override
    public boolean finishComposingText() {
        if (DEBUG) Log.w(TAG, "finishComposingText()" + dumpState());
        boolean r = super.finishComposingText();
        updateText();
        notifyImeSelection();
        return r;
    }

    @Override
    public boolean commitCorrection(android.view.inputmethod.CorrectionInfo correctionInfo) {
        if (DEBUG) Log.w(TAG, "commitCorrection()");
        return super.commitCorrection(correctionInfo);
    }

    private String dumpState() {
        final Editable c = getEditable();
        if (c == null) return "";
        return " [text=\"" + c + "\" sel=" + Selection.getSelectionStart(c) + "," + Selection.getSelectionEnd(c)
                + " comp=" + getComposingSpanStart(c) + "," + getComposingSpanEnd(c) + "]";
    }

    /**
     * 目标 View（SDLDummyEdit）自身的文本始终为空，真正的文本在分离的 mEditText 里，
     * 系统因此不会向输入法回报 onUpdateSelection。Gboard 新版依赖这个回报来校对自己维护的
     * 文本镜像，缺失时它会按过期的光标位置继续改写，导致中途插字、重复字。这里手动补报。
     */
    private void notifyImeSelection() {
        if (mBatchDepth > 0) return;
        final Editable c = getEditable();
        if (c == null || mView == null) return;
        try {
            InputMethodManager imm = (InputMethodManager) mView.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.updateSelection(mView, Selection.getSelectionStart(c), Selection.getSelectionEnd(c),
                        getComposingSpanStart(c), getComposingSpanEnd(c));
            }
        } catch (Throwable t) {
            if (DEBUG) Log.w(TAG, "updateSelection failed: " + t);
        }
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
        // 游戏输入框只能在末尾追加/退格，所以本地光标必须始终停在末尾。
        // Gboard 用 replaceText(start, end, text, 1) 给前面的字加声调后，光标会被放到被替换字符之后
        // （中间位置），之后输入的字就插进了词的中间，游戏端为了对齐又会反复退格重打，越错越乱。
        final int len = content.length();
        if (Selection.getSelectionStart(content) != len || Selection.getSelectionEnd(content) != len) {
            Selection.setSelection(content, len);
        }
        // SDL 的 nativeCommitText 在文本输入通道关闭时会静默丢弃文本，
        // 而退格键事件照常送达：若此时仍推进 mCommittedText，就会"只删不补"，
        // 本地记录与游戏输入框永久失配。通道关闭时不发送也不推进，待通道恢复后按差量补发。
        if (!isNativeChannelOpen()) {
            if (DEBUG) Log.w(TAG, "text input channel inactive, update deferred");
            return;
        }

        String text = getSettledText();
        if (DEBUG) Log.w(TAG, "updateText sent=\"" + mCommittedText + "\" -> now=\"" + text + "\"");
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

        if (DEBUG) Log.w(TAG, "diff: keep=" + matchLength + " backspaces=" + (mCommittedText.codePointCount(matchLength, mCommittedText.length()))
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

