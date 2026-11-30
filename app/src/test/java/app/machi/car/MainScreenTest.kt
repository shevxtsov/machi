package app.machi.car

import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.testing.TestCarContext
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MainScreenTest {

    private val carContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())

    @Test
    fun mainTemplateIsMapWithGridOfFiveCards() {
        val screen = MainScreen(carContext, "Осака · Синсэкай")
        val template = screen.onGetTemplate() as MapWithContentTemplate
        val grid = template.contentTemplate as GridTemplate

        assertEquals("Осака · Синсэкай", grid.header?.title.toString())
        val titles = grid.singleList!!.items.map { (it as GridItem).title.toString() }
        assertEquals(listOf("Скорость", "Топливо", "Запас хода", "Пробег", "Погода"), titles)
        assertNotNull(template.actionStrip)
        assertEquals(1, template.actionStrip!!.actions.size)
    }

    @Test
    fun repeatedTemplatesKeepTitlesAndCount() {
        val screen = MainScreen(carContext, "Осака · Синсэкай")
        val first = (screen.onGetTemplate() as MapWithContentTemplate).contentTemplate as GridTemplate
        val second = (screen.onGetTemplate() as MapWithContentTemplate).contentTemplate as GridTemplate
        assertEquals(first.singleList!!.items.size, second.singleList!!.items.size)
        assertEquals(
            first.singleList!!.items.map { (it as GridItem).title.toString() },
            second.singleList!!.items.map { (it as GridItem).title.toString() },
        )
    }
}
