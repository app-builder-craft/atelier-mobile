package atelier.mobile.moteur

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class StockageMoteurTest {
    @Test
    fun choisitUnSousDossierPrive() {
        val sansSauvegarde = File("no_backup")
        assertEquals(File(sansSauvegarde, "moteur"), dossierMoteur(sansSauvegarde))
    }
}
