package app.mystery0.ims.tensor.viewmodel

import android.app.Application
import android.app.LocaleManager
import android.content.Intent
import android.os.LocaleList
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.application
import androidx.lifecycle.viewModelScope
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.diagnostics.DiagnosticsExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.xmlpull.v1.XmlPullParser

class AppSettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = (application as app.mystery0.ims.tensor.Application).settings
    val theme = settings.theme
    val idleStopEnabled = settings.idleStopEnabled
    val idleStopMinutes = settings.idleStopMinutes
    private val autoStart = (application as app.mystery0.ims.tensor.Application).embeddedAutoStart
    val autoStartEnabled = settings.autoStartEnabled
    val autoStartState = autoStart.state
    fun setAutoStartEnabled(enabled: Boolean) = autoStart.setEnabled(enabled)

    fun setIdleStopEnabled(enabled: Boolean) = settings.setIdleStopEnabled(enabled)
    fun setIdleStopMinutes(minutes: Int) = settings.setIdleStopMinutes(minutes)

    fun selectTheme(theme: app.mystery0.ims.tensor.AppTheme) = settings.setTheme(theme)

    private val _exportingDiagnostics = MutableStateFlow(false)
    val exportingDiagnostics = _exportingDiagnostics.asStateFlow()

    fun exportDiagnostics() {
        if (_exportingDiagnostics.value) return
        _exportingDiagnostics.value = true
        viewModelScope.launch {
            try {
                val result = DiagnosticsExporter(application).export()
                val authority = "${application.packageName}.logcat_fileprovider"
                val uri = FileProvider.getUriForFile(application, authority, result.zipFile)
                val shareIntent = Intent(Intent.ACTION_SEND)
                    .setType("application/zip")
                    .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(Intent.EXTRA_STREAM, uri)
                application.startActivity(
                    Intent.createChooser(
                        shareIntent,
                        application.getString(R.string.diagnostics_share_title),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.e(TAG, "Failed to export diagnostic report", error)
                Toast.makeText(application, R.string.diagnostics_export_failed, Toast.LENGTH_LONG).show()
            } finally {
                _exportingDiagnostics.value = false
            }
        }
    }

    private val localeManager = application.getSystemService(LocaleManager::class.java)

    // 与系统声明共用语言列表，新增翻译时不需要另维护一份选择器名单。
    val supportedLanguageTags: List<String> = application.resources.getXml(R.xml.locales_config).use { parser ->
        buildList {
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.name == "locale") {
                    parser.getAttributeValue("http://schemas.android.com/apk/res/android", "name")
                        ?.let { add(it) }
                }
                parser.next()
            }
        }
    }
    private val _languageTag = MutableStateFlow(localeManager.applicationLocales.toLanguageTags())
    val languageTag = _languageTag.asStateFlow()

    fun refreshLanguage() {
        _languageTag.value = localeManager.applicationLocales.toLanguageTags()
    }

    fun selectLanguage(tag: String) {
        require(tag.isEmpty() || tag in supportedLanguageTags)
        // minSdk 为 33，直接使用系统 API 持久化；空列表表示跟随系统，不复制偏好设置。
        val locales = LocaleList.forLanguageTags(tag)
        if (localeManager.applicationLocales != locales) localeManager.applicationLocales = locales
        refreshLanguage()
    }

    companion object {
        private const val TAG = "AppSettingsViewModel"
    }
}
