package app.kf.bench

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import app.kf.data.AndroidFiles
import app.kf.presentation.ForumModel
import app.kf.presentation.Reader
import app.kf.site.ForumClient
import app.kf.ui.AndroidKfApp
import kotlinx.coroutines.CoroutineScope

internal fun createModel(app: Application, scope: CoroutineScope) = ForumModel(scope, AndroidFiles(app)) { session, persist ->
    ForumClient(session, persist, localClient())
}
internal fun readingPages(reader: Reader) = reader.reading.state.value.pages.size
internal fun background(model: ForumModel) = model.onBackground()

@Composable
internal fun RenderForum(model: ForumModel) = AndroidKfApp(model) { enabled, back -> BackHandler(enabled, back) }
