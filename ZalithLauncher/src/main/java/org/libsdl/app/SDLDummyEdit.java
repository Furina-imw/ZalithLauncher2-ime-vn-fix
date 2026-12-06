/*
 * This file is part of SDL3 android-project java code.
 * Licensed under the zlib license: https://www.libsdl.org/license.php
 */

package org.libsdl.app;

import android.content.Context;
import android.text.InputType;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/* This is a fake invisible editor view that receives the input and defines the
 * pan&scan region
 */
public class SDLDummyEdit extends View implements View.OnKeyListener
{
    /** true：去掉 NO_SUGGESTIONS 等标志，让输入法使用标准的合成文本模式 */
    private static final boolean FORCE_STANDARD_TEXT_MODE = false;

    InputConnection ic;
    int input_type;

    SDLDummyEdit(Context context) {
        super(context);
        setFocusableInTouchMode(true);
        setFocusable(true);
        setOnKeyListener(this);
    }

    void setInputType(int input_type) {
        this.input_type = input_type;
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public boolean onKey(View v, int keyCode, KeyEvent event) {
        if (!SdlImeController.isInputAccepted()) {
            //文本输入通道关闭后，编辑文本的view不应再参与输入
            SdlImeController.requestHide(SdlImeController.Source.BACK);
            return true;
        }
        return SDLActivity.handleKeyEvent(v, keyCode, event, ic);
    }

    //
    @Override
    public boolean onKeyPreIme (int keyCode, KeyEvent event) {
        // As seen on StackOverflow: http://stackoverflow.com/questions/7634346/keyboard-hide-event
        // FIXME: Discussion at http://bugzilla.libsdl.org/show_bug.cgi?id=1639
        // FIXME: This is not a 100% effective solution to the problem of detecting if the keyboard is showing or not
        // FIXME: A more effective solution would be to assume our Layout to be RelativeLayout or LinearLayout
        // FIXME: And determine the keyboard presence doing this: http://stackoverflow.com/questions/2150078/how-to-check-visibility-of-software-keyboard-in-android
        // FIXME: An even more effective way would be if Android provided this out of the box, but where would the fun be in that :)
        if (event.getAction() == KeyEvent.ACTION_UP && keyCode == KeyEvent.KEYCODE_BACK) {
            SdlImeController.requestHide(SdlImeController.Source.BACK);
        }
        return super.onKeyPreIme(keyCode, event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !SdlImeController.isInputAccepted()) {
            SdlImeController.requestHide(SdlImeController.Source.BACK);
        }
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        ic = new SDLInputConnection(this, true);

        // Minecraft 经 SDL 传来的 inputType 带有"不要建议"之类的标志时，Gboard 会退化成"逐字 commitText +
        // 事后 replaceText 改写"的模式：它不再把正在输入的词作为合成文本交给编辑器，既丢失词边界
        // （越南语 Telex 的声调要回头改前面的字），候选栏也乱。这里去掉这些标志，让输入法走标准的合成路径。
        int type = input_type;
        Log.w("SDLDummyEdit", "onCreateInputConnection inputType=0x" + Integer.toHexString(type));
        if (FORCE_STANDARD_TEXT_MODE && (type & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT) {
            int variation = type & InputType.TYPE_MASK_VARIATION;
            type &= ~(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_MASK_VARIATION);
            // 密码类保持原样，其余统一按普通文本
            type |= (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
                    ? variation : InputType.TYPE_TEXT_VARIATION_NORMAL;
            Log.w("SDLDummyEdit", "forced inputType=0x" + Integer.toHexString(type));
        }
        outAttrs.inputType = type;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI |
                              EditorInfo.IME_FLAG_NO_FULLSCREEN /* API 11 */;

        return ic;
    }
}

