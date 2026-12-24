/*
 * Assets -> Smart Checklist, ScriptRunner for Jira Data Center uchun
 *
 * Serverga fayl qo'yilmaydi: shu matn to'liq nusxalanib, ScriptRunner'ning inline script oynasiga qo'yiladi.
 * O'rni: workflow > Create transition > Post functions > Custom script post-function,
 *        ro'yxatda BIRINCHI, "Creates the issue originally" dan OLDIN.
 * Xato bo'lsa tiket baribir ochiladi, sababi atlassian-jira.log ga yoziladi.
 */
import com.atlassian.jira.component.ComponentAccessor

// ---------- SOZLAMALAR: o'zingiznikiga almashtiring ----------
def PROJECT_KEY        = "HELP"   // pochtadan tiket ochiladigan loyiha kaliti
def CHECKLIST_FIELD    = "Checklists"  // Smart Checklist ilovasi o'zi yaratgan maydon nomi
def SCHEMA_KEY         = "KEY"  // Assets obyekt kalitining bosh qismi
def ITEMS_AQL          = 'objectType = "Information System"'   // ichki turlar bilan: objectType IN objectTypeAndChildren("Information System")
def HEADER             = ""            // ixtiyoriy sarlavha, masalan "Axborot tizimlari"
def RUN_AS_USER        = ""            // ixtiyoriy: Assets'ni o'qiy oladigan xizmat hisobi (username)
def DEBUG              = false         // Test'da true: natija logga yoziladi
// --------------------------------------------------------------
def MAX_LENGTH = 32767   // Smart Checklist "Checklists" maydonining chegarasi
def TAG = "[assets-smart-checklist]"

def auth = ComponentAccessor.getJiraAuthenticationContext()
def originalUser = auth.getLoggedInUser()

try {
    if (issue.getProjectObject()?.getKey() != PROJECT_KEY) {
        return true
    }

    def fields = ComponentAccessor.getCustomFieldManager().getCustomFieldObjectsByName(CHECKLIST_FIELD)
    if (fields?.size() != 1) {
        log.error("${TAG} '${CHECKLIST_FIELD}' nomli maydon ${fields?.size() ?: 0} ta, 1 ta bo'lishi kerak".toString())
        return true
    }
    def field = fields[0]
    if (issue.getCustomFieldValue(field)?.toString()?.trim()) {
        return true   // checklist allaqachon bor, ustidan yozilmaydi
    }

    if (RUN_AS_USER) {
        def serviceUser = ComponentAccessor.getUserManager().getUserByName(RUN_AS_USER)
        if (serviceUser == null) {
            log.error("${TAG} foydalanuvchi topilmadi: ${RUN_AS_USER}".toString())
            return true
        }
        auth.setLoggedInUser(serviceUser)
    }

    def iqlFacadeClass = ComponentAccessor.getPluginAccessor().getClassLoader().findClass(
        "com.riadalabs.jira.plugins.insight.channel.external.api.facade.IQLFacade")
    def iqlFacade = ComponentAccessor.getOSGiComponentInstanceOfType(iqlFacadeClass)

    // Yangi versiyalarda findObjects, eskilarida findObjectsByIQL
    def objects
    try {
        objects = iqlFacade.findObjects(ITEMS_AQL)
    } catch (MissingMethodException ignored) {
        objects = iqlFacade.findObjectsByIQL(ITEMS_AQL)
    }

    // Boshqa schema'da shu nomli object type bo'lsa, uning obyektlari ro'yxatga aralashmasligi uchun kalit tekshiriladi.
    // Qator uzilishi yangi band ochib yuboradi, [ ] esa status deb o'qiladi.
    def items = objects.findAll { it.getObjectKey().startsWith(SCHEMA_KEY + "-") }
        .collect { it.getName().replaceAll(/\s+/, " ").trim().replace("[", "\\[").replace("]", "\\]") }
        .sort { it.toLowerCase() }

    if (!items) {
        log.error("${TAG} Assets 0 ta band qaytardi (schema ${SCHEMA_KEY}, AQL: ${ITEMS_AQL}, user: ${auth.getLoggedInUser()?.getName()})".toString())
        return true
    }

    def lines = items.collect { "- " + it }
    if (HEADER) {
        lines.add(0, "# " + HEADER)
    }
    def checklist = lines.join("\n")
    if (checklist.length() > MAX_LENGTH) {
        log.error("${TAG} checklist ${checklist.length()} belgi, chegara ${MAX_LENGTH}; yozilmadi".toString())
        return true
    }

    issue.setCustomFieldValue(field, checklist)
    if (DEBUG) {
        log.warn("${TAG} ${items.size()} ta band yozildi:\n${checklist}".toString())
    }
} catch (Throwable e) {
    log.error("${TAG} checklist yozilmadi: ${e}".toString(), e)
} finally {
    if (RUN_AS_USER) {
        auth.setLoggedInUser(originalUser)
    }
}
return true
