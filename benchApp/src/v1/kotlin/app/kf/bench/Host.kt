package app.kf.bench

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import app.kf.mobile.AndroidFiles
import app.kf.presentation.ForumModel
import app.kf.presentation.Reader
import app.kf.ui.KfApp
import kotlinx.coroutines.CoroutineScope

internal fun createModel(app: Application, scope: CoroutineScope) = ForumModel(scope, AndroidFiles(app))
internal fun readingPages(reader: Reader) = if (reader.reading.state.value.value == null) 0 else 1
internal fun background(model: ForumModel) = Unit

@Composable
internal fun RenderForum(model: ForumModel) = KfApp(model) { enabled, back -> BackHandler(enabled, back) }
