package fr.shadoow.cmrec

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import androidx.work.WorkManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Parcours à l'écran sur une installation neuve, avec captures. */
@RunWith(AndroidJUnit4::class)
class UiTest {
    @get:Rule val perms: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33)
        GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS) else GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val dev = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private var n = 0

    private fun shot(name: String) { dev.waitForIdle(); Thread.sleep(500); dev.takeScreenshot(File(ctx.getExternalFilesDir(null), "%02d-$name.png".format(java.util.Locale.ROOT, ++n))) }
    private fun bottom() { repeat(5) { dev.swipe(dev.displayWidth / 2, dev.displayHeight * 3 / 4, dev.displayWidth / 2, dev.displayHeight / 4, 12) }; dev.waitForIdle() }
    /** Remonte en haut de la page, puis choisit un service. */
    private fun top(t: String) { repeat(6) { dev.swipe(dev.displayWidth / 2, dev.displayHeight * 3 / 10, dev.displayWidth / 2, dev.displayHeight * 3 / 4, 12) }; dev.waitForIdle(); click(t, By.text(t)) }
    private fun find(t: String, sec: Long = 15, contains: Boolean = false) = dev.wait(Until.findObject(if (contains) By.textContains(t) else By.text(t)), sec * 1000)
        ?: run { shot("introuvable"); throw AssertionError("« $t » introuvable") }
    private fun tap(t: String) {
        for (i in 1..3) {   // une page longue peut demander plusieurs essais sur un émulateur lent
            if (dev.wait(Until.findObject(By.text(t)), 1500) != null) break
            runCatching { UiScrollable(UiSelector().scrollable(true)).scrollTextIntoView(t) }
        }
        click(t, By.text(t))
    }
    private fun fields() = By.clazz("android.widget.EditText").let { dev.wait(Until.hasObject(it), 15_000); dev.findObjects(it) }
    /** L'écran peut se redessiner entre la recherche et l'appui : on recommence alors. */
    private fun click(what: String, sel: androidx.test.uiautomator.BySelector) {
        repeat(4) {
            val o = dev.wait(Until.findObject(sel), 10_000) ?: run { shot("introuvable"); throw AssertionError("« $what » introuvable") }
            try { o.click(); dev.waitForIdle(); return } catch (e: androidx.test.uiautomator.StaleObjectException) { Thread.sleep(300) }
        }
        throw AssertionError("« $what » instable")
    }
    private fun desc(t: String) = click(t, By.desc(t))

    @Test fun parcours() {
        Endpoints.update = "http://127.0.0.1:9"        // aucune recherche de mise à jour pendant le parcours
        WorkManager.getInstance(ctx).cancelAllWork().result.get()
        listOf("sessions", "courses", "pdfs", "transcripts", "prompt", "subjects.json").forEach { File(ctx.filesDir, it).deleteRecursively() }
        listOf("cmrec", "secrets").forEach { ctx.getSharedPreferences(it, 0).edit().clear().commit() }
        Subjects.refresh(ctx); Courses.refresh(ctx); Sessions.refresh(ctx); speak(ctx)
        val ai = FakeGemini(InstrumentationRegistry.getInstrumentation().context.assets.open("cours_exemple.md").use { it.readBytes().decodeToString() })
        Endpoints.gemini = ai.web.url("/").toString().trimEnd('/')
        dev.wakeUp(); dev.executeShellCommand("wm dismiss-keyguard")
        ctx.startActivity(Intent(ctx, fr.shadoow.cmrec.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))

        find("Étape 1 sur 5"); shot("accueil-1"); tap("Continuer")
        find("Étape 2 sur 5"); shot("accueil-2-cle"); tap("Passer")
        find("Étape 3 sur 5"); shot("accueil-3-rangement"); tap("Passer")
        find("Étape 4 sur 5"); shot("accueil-4-comptes"); tap("Passer")
        find("Étape 5 sur 5"); shot("accueil-5-matiere"); tap("Commencer")
        find("Aucune matière"); shot("vide")
        tap("Ajouter une matière")
        fields()[0].text = "Bases de données"
        fields()[1].text = "BD"
        shot("nouvelle-matiere"); tap("Fiche"); shot("style"); tap("Voir un exemple"); find("Aperçu", 90); Thread.sleep(2500); shot("exemple-style"); desc("Retour")
        // la saisie est toujours là, puis une destination de plus
        tap("Réglage général"); tap("Discord"); shot("rangement-matiere"); tap("Discord"); tap("Réglage général")
        tap("Enregistrer")
        find("BD"); shot("accueil"); Subjects.all.value.single().let { assertEquals("BD", it.code); assertEquals("fiche", it.style); assertEquals("", it.storage) }
        // doublon refusé
        tap("Ajouter une matière"); fields()[0].text = "bases de donnees"
        find("Une matière porte déjà ce nom."); dev.pressBack()
        if (!dev.wait(Until.hasObject(By.text("BD")), 3000)) { dev.pressBack(); find("BD") }   // le premier retour a pu ne fermer que le clavier

        // enregistrement écran éteint, sans clé, puis clé ajoutée
        tap("BD"); tap("Démarrer"); find("Arrêter"); shot("enregistrement")
        dev.sleep(); Thread.sleep(20_000)
        val live = Sessions.all.value.single { it.live }
        assertTrue("toujours en cours écran éteint", live.runStart > 0)
        assertTrue("l'audio avance", Sessions.chunkFile(ctx, live.sid, 0).length() > 15 * 2000)
        dev.wakeUp(); dev.executeShellCommand("wm dismiss-keyguard")
        dev.openNotification(); find("BD"); shot("notification")
        dev.executeShellCommand("cmd statusbar collapse")          // sinon les appuis suivants visent la notification
        assertTrue("volet refermé", dev.wait(Until.hasObject(By.pkg(ctx.packageName).text("Pause")), 10_000)); Thread.sleep(1500)
        tap("Pause"); find("Reprendre").click(); find("Pause")
        tap("Arrêter"); find("Arrêter l’enregistrement ?"); shot("arret")
        dev.findObjects(By.text("Arrêter")).last().click()
        find("Compte ou clé API à ajouter ou à corriger", 40); shot("sans-cle")
        Secrets.set(ctx, Secrets.ai("gemini"), "cle-de-test"); Processing.resync(ctx, null)
        val end = System.currentTimeMillis() + 60_000
        while (Courses.all.value.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(200)
        assertEquals(1, Courses.all.value.size)
        find("Rangé : téléphone"); shot("cours-pret")
        desc("Actions"); shot("actions"); tap("Ouvrir"); Thread.sleep(2500); shot("lecture"); desc("Retour"); desc("Retour")

        desc("Réglages"); shot("reglages")
        for ((t, name) in listOf("Compte ou clé API" to "cle", "Prompt de rédaction" to "prompt", "Serveur personnel" to "serveur", "Notion" to "notion", "Discord" to "discord")) {
            find(t).click(); Thread.sleep(700); shot(name); if (name == "cle") {
                top("ChatGPT"); find("Continuer avec ChatGPT"); shot("cle-chatgpt"); bottom(); shot("cle-chatgpt-donnees")
                top("OpenRouter"); find("Continuer avec OpenRouter"); shot("cle-openrouter"); bottom(); find("OpenRouter : cet", contains = true); shot("cle-openrouter-donnees")
                top("Claude"); shot("cle-claude"); bottom(); find("Claude : Anthropic", contains = true); shot("cle-claude-donnees")
            }; desc("Retour"); find("Réglages")
        }
        desc("Retour"); find("BD").longClick(); find("Archiver"); shot("appui-long"); tap("Supprimer")
        find("Les supprimer du téléphone"); shot("suppression"); tap("Annuler")
        assertNotNull(Subjects.all.value.single())
        // changement de langue : on reste sur les réglages, et l'arabe se lit de droite à gauche
        desc("Réglages")
        for ((name, settings, back) in listOf(Triple("العربية", "الإعدادات", null), Triple("中文", "设置", null), Triple("हिन्दी", null, null), Triple("Français", "Réglages", "Retour"))) {
            tap(if (name == "العربية") "Langue" else ctx.tr(R.string.language)); tap(name); Thread.sleep(2500)
            if (settings != null) assertEquals(settings, ctx.tr(R.string.settings))
            find(ctx.tr(R.string.settings)); shot("langue-" + ctx.tr(R.string.lang)); if (back != null) desc(back)
        }
        ai.web.shutdown()
    }
}
