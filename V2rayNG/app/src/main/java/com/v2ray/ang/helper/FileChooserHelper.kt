package com.v2ray.ang.helper

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toast
import com.v2ray.ang.util.LogUtil

/**
 * Helper for choosing and creating files using Android Storage Access Framework.
 * Supports both file selection (ACTION_GET_CONTENT) and file creation (CreateDocument).
 *
 * The result handlers are supplied once, when the owning activity is
 * created and the launchers are registered. The system can return a
 * picker result to a NEW activity instance (process death or
 * recreation while the picker was open); a callback captured at
 * button-click time belongs to the dead instance and the result
 * would be silently dropped. Handlers bound at registration always
 * belong to the live instance that receives the result.
 */
class FileChooserHelper(
    private val activity: ComponentActivity,
    private val onFileChosen: (Uri?) -> Unit,
    private val onDocumentCreated: (Uri?) -> Unit
) {
    private val fileChooserLauncher: ActivityResultLauncher<Intent> =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data
            if (result.resultCode == Activity.RESULT_OK && uri != null) {
                onFileChosen(uri)
            } else {
                onFileChosen(null)
            }
        }

    private val documentCreateLauncher: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            onDocumentCreated(uri)
        }

    /**
     * Launch file chooser with ACTION_GET_CONTENT intent to select an existing file.
     * The result goes to the handler given at registration.
     *
     * @param mimeType MIME type filter for files
     */
    fun launch(mimeType: String = "*/*") {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = mimeType
            addCategory(Intent.CATEGORY_OPENABLE)
        }

        try {
            fileChooserLauncher.launch(
                Intent.createChooser(intent, activity.getString(R.string.title_file_chooser))
            )
        } catch (ex: ActivityNotFoundException) {
            LogUtil.e(AppConfig.TAG, "File chooser activity not found", ex)
            activity.toast(R.string.toast_require_file_manager)
            onFileChosen(null)
        }
    }

    /**
     * Launch document creator to create a new file at user-selected location.
     * The result goes to the handler given at registration.
     *
     * @param fileName Default file name for the new document
     */
    fun createDocument(fileName: String) {
        try {
            documentCreateLauncher.launch(fileName)
        } catch (ex: ActivityNotFoundException) {
            LogUtil.e(AppConfig.TAG, "Document creator activity not found", ex)
            activity.toast(R.string.toast_require_file_manager)
            onDocumentCreated(null)
        }
    }
}
