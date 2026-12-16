package com.qbook.reader;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import org.json.JSONObject;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Map;

/** Read-only audit: never launches activities, clears preferences, or writes app data. */
public class StateAuditRunner extends Instrumentation {
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
    @Override public void onStart() {
        Bundle output=new Bundle();
        try {
            if(!getTargetContext().getPackageName().equals("com.qbook.reader"))throw new AssertionError("Wrong audit target");
            JSONObject saved=new JSONObject();
            for(Map.Entry<String,?> entry:getTargetContext().getSharedPreferences("reading",0).getAll().entrySet()) {
                if(entry.getKey().startsWith("position-") || entry.getKey().equals("bookmarks"))saved.put(entry.getKey(),entry.getValue());
            }
            output.putString("readingState",saved.toString());
            output.putString("version",getTargetContext().getPackageManager().getPackageInfo(getTargetContext().getPackageName(),0).versionName);
            output.putString("audit","read-only");finish(Activity.RESULT_OK,output);
        } catch(Throwable error) {
            StringWriter stack=new StringWriter();error.printStackTrace(new PrintWriter(stack));
            output.putString("stream",stack.toString());finish(Activity.RESULT_CANCELED,output);
        }
    }
}
