package com.qbook.reader;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.WebView;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Uses only platform APIs, independent of libraries removed or inlined by R8. */
public class OptimizedSmokeRunner extends Instrumentation {
    private Activity activity;
    interface Condition { boolean get() throws Exception; }
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            require(getTargetContext().getPackageName().endsWith(".optimizedvalidation"), "Wrong test target");
            getTargetContext().getSharedPreferences("reading", 0).edit().clear().commit();
            activity = startActivitySync(new Intent().setComponent(new ComponentName(getTargetContext().getPackageName(), "com.qbook.reader.MainActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            waitFor("library", () -> find(getUiAutomation().getRootInActiveWindow(), null, false, true) != null);
            Bundle input = new Bundle();
            input.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Ace the");
            require(find(getUiAutomation().getRootInActiveWindow(), null, false, true).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, input), "Search input");
            click("Ace the Data Science Interview", false);
            waitFor("reader", () -> "\"true\"".equals(js("document.documentElement.dataset.ready")));
            require("109".equals(js("BOOK_DATA.feed.length")), "Section count");
            require("true".equals(js("BOOK_DATA.feed.every(p=>!p.markdown&&!p.blocks)")), "Metadata only");
            js("window.optimizedSentinel='retained'");
            String next = js("BOOK_DATA.feed[1].id");
            click("Next section", true);
            waitFor("next section", () -> next.equals(js("document.getElementById('question-feed').dataset.activeQuestion")));
            require("\"retained\"".equals(js("window.optimizedSentinel")), "Document reloaded");
            require("true".equals(js("JSON.parse(ReaderBridge.page(BOOK_DATA.feed[108].id,'sections')).blocks.length>0")), "Distant page");
            click("Aa", false); click("Night", false); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            waitFor("live typography", () -> "\"Night\"".equals(js("document.documentElement.dataset.theme")) && "\"true\"".equals(js("document.documentElement.dataset.ready")));
            require("\"retained\"".equals(js("window.optimizedSentinel")), "Style reloaded document");
            click("Explain section with ChatGPT", true);
            waitFor("six study prompts", () -> node("Quiz me", false) != null && node("Explain this section", false) != null);
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            require("true".equals(js("document.querySelectorAll('.question-scroll').length<=3")), "Too many mounted pages");
            result.putString("stream", "OK: optimized library, bridge, on-demand pages, live navigation, typography, and six AI actions.\n");
            result.putString("optimizedSmoke", "passed");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            StringWriter stack = new StringWriter(); error.printStackTrace(new PrintWriter(stack));
            result.putString("stream", stack.toString()); result.putString("optimizedSmoke", "failed");
            finish(Activity.RESULT_CANCELED, result);
        }
    }
    private void require(boolean value, String label) { if (!value) throw new AssertionError(label); }
    private void waitFor(String label, Condition condition) throws Exception {
        long end = SystemClock.uptimeMillis() + 20000;
        while (SystemClock.uptimeMillis() < end) { if (condition.get()) return; SystemClock.sleep(100); }
        throw new AssertionError("Timed out: " + label);
    }
    private WebView web(View view) {
        if (view instanceof WebView) return (WebView) view;
        if (view instanceof ViewGroup) for (int i=0; i<((ViewGroup)view).getChildCount(); i++) {
            WebView found=web(((ViewGroup)view).getChildAt(i)); if(found!=null)return found;
        }
        return null;
    }
    private String js(String script) throws Exception {
        CountDownLatch latch=new CountDownLatch(1); String[] answer={"null"};
        runOnMainSync(() -> {
            WebView view=web(activity.getWindow().getDecorView());
            if(view==null)latch.countDown();
            else view.evaluateJavascript(script, value -> {answer[0]=value;latch.countDown();});
        });
        require(latch.await(10,TimeUnit.SECONDS),"WebView script timeout");return answer[0];
    }
    private AccessibilityNodeInfo find(AccessibilityNodeInfo root,String text,boolean description,boolean editable) {
        if(root==null)return null;
        CharSequence value=description?root.getContentDescription():root.getText();
        if(editable?root.isEditable():value!=null && value.toString().equals(text))return root;
        for(int i=0;i<root.getChildCount();i++) {
            AccessibilityNodeInfo found=find(root.getChild(i),text,description,editable);if(found!=null)return found;
        }
        return null;
    }
    private AccessibilityNodeInfo node(String text,boolean description) {return find(getUiAutomation().getRootInActiveWindow(),text,description,false);}
    private void click(String text,boolean description) throws Exception {
        waitFor(text,()->node(text,description)!=null);
        AccessibilityNodeInfo target=node(text,description);
        while(!target.isClickable() && target.getParent()!=null)target=target.getParent();
        require(target.performAction(AccessibilityNodeInfo.ACTION_CLICK),"Cannot click " + text);
    }
}
