package com.example.defraapp;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;

import source.defra.DefraCollectionOptions;
import source.defra.DefraException;
import source.defra.DefraNode;
import source.defra.DefraNodeInitOptions;

/**
 * Starts a DefraDB node in app-private storage, adds a User collection and a
 * document to it, and shows the result of querying it.
 *
 * Classes found in the linked DefraDB .aar:
 *   source.defra.DefraCollection
 *   source.defra.DefraCollectionOptions
 *   source.defra.DefraException
 *   source.defra.DefraIdentity
 *   source.defra.DefraIdentityResult
 *   source.defra.DefraNewNodeResult
 *   source.defra.DefraNode
 *   source.defra.DefraNodeInitOptions
 *   source.defra.DefraPeerKeyring
 *   source.defra.DefraRemoteSigner
 *   source.defra.DefraReplicationFilter
 *   source.defra.DefraResult
 *   source.defra.DefraSignRetryableException
 *   source.defra.DefraTransaction
 *   source.defra.DefraTransactionResult
 *   source.defra.Durations
 *   source.defra.NativeCallbacks
 *   source.defra.NativeLoader
 */
public class MainActivity extends Activity {

    private static final String TAG = "DefraApp";
    private static final String SCHEMA = "type User { name: String age: Int }";

    private final StringBuilder output = new StringBuilder();
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        status = new TextView(this);
        status.setPadding(48, 48, 48, 48);
        status.setTextIsSelectable(true);

        // On Android 15 and later, apps targeting API 35+ are drawn edge to edge,
        // behind the status and navigation bars. fitsSystemWindows insets the
        // content so it isn't hidden under them.
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(status);
        setContentView(scroll);

        // App-private storage, which needs no permission.
        File defraRoot = new File(getFilesDir(), "defradb");

        // DefraDB calls block, so they run off the main thread.
        new Thread(() -> runDemo(defraRoot), "defradb-demo").start();
    }

    private void runDemo(File defraRoot) {
        show("DefraDB root: " + defraRoot.getAbsolutePath());
        if (!defraRoot.exists() && !defraRoot.mkdirs()) {
            show("Failed to create " + defraRoot);
            return;
        }

        DefraNodeInitOptions options = new DefraNodeInitOptions();
        options.dbPath = defraRoot.getAbsolutePath();  // kept between runs

        DefraNode node = null;
        try {
            node = new DefraNode(options);
            show("Node started: DefraDB " + node.getVersion(false, false).trim());

            // The database is kept between runs, so the collection and the
            // document are added only the first time.
            DefraCollectionOptions users = new DefraCollectionOptions();
            users.name = "User";
            if (!hasCollection(node, users.name)) {
                node.addCollection(SCHEMA);
                show("Added collection: " + SCHEMA);
            }
            String chris = node.executeQuery(
                    "{ User(filter: {name: {_eq: \"Chris\"}}) { _docID } }", "", "");
            if (!chris.contains("_docID")) {
                node.addDocument("{\"name\": \"Chris\", \"age\": 37}", false, "", users);
                show("Added document: name Chris, age 37");
            }

            String result = node.executeQuery("{ User { name age } }", "", "");
            show("\nQuery { User { name age } }:\n" + result);
        } catch (DefraException | RuntimeException | LinkageError e) {
            // LinkageError covers DefraDB's native library failing to load.
            Log.e(TAG, "DefraDB demo failed", e);
            show("\nError: " + e);
        } finally {
            if (node != null) {
                try {
                    node.close();
                } catch (DefraException e) {
                    Log.w(TAG, "Closing the node failed", e);
                }
            }
        }
    }

    private static boolean hasCollection(DefraNode node, String name) {
        try {
            node.getCollectionByName(name);
            return true;
        } catch (DefraException e) {
            return false;
        }
    }

    /** Adds a line to the on-screen output and to Logcat. */
    private void show(String line) {
        Log.i(TAG, line);
        synchronized (output) {
            output.append(line).append('\n');
            String text = output.toString();
            runOnUiThread(() -> status.setText(text));
        }
    }
}
