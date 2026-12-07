package you.deepfuck.shortvideo

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.startup.AppInitializer
import androidx.work.WorkManagerInitializer
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TvBoxActivityLaunchTest {
    private lateinit var application: Application

    @Before
    fun setUp() {
        application = RuntimeEnvironment.getApplication()
        AppInitializer.getInstance(application).initializeComponent(WorkManagerInitializer::class.java)
    }

    @Test
    fun androidViewModelFactoryInstantiatesDualTrackViewModelViaSingleArgConstructor() {
        val ctor = DualTrackViewModel::class.java.getConstructor(Application::class.java)
        assertNotNull(ctor)

        val vm = ViewModelProvider.AndroidViewModelFactory.getInstance(application)
            .create(DualTrackViewModel::class.java)
        assertNotNull(vm)
        // Standalone mode boots immediately into 4-Tab state with bundled TVBox sources ready
        org.junit.Assert.assertTrue(vm.state.value.sources.isNotEmpty() || vm.engine.sources().isNotEmpty())
    }

    @Test
    fun tvBoxActivityLaunchesAndRendersComposeWithoutCrash() {
        val controller = Robolectric.buildActivity(TvBoxActivity::class.java).setup()
        val activity = controller.get()
        assertNotNull(activity)
        controller.pause().stop().destroy()
    }
}
