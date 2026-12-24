/*
 * Assets -> Smart Checklist: ScriptRunner listener (Jira Data Center)
 *
 * Qayerda: ScriptRunner > Listeners > Custom listener. Event: Issue Created. Loyiha: pochta loyihasi.
 * Nima qiladi: yangi tiketning bo'sh checklist'iga Assets'dagi "Information System" ro'yxatini yozadi.
 * Xato bo'lsa tiketga ta'sir qilmaydi, sababi atlassian-jira.log ga yoziladi.
 */
import com.atlassian.jira.bc.user.search.UserSearchService
import com.atlassian.jira.component.ComponentAccessor
import com.atlassian.jira.event.type.EventDispatchOption
import com.atlassian.jira.issue.index.IssueIndexingService

// ---------- SOZLAMALAR: o'zingiznikiga almashtiring ----------
def PROJECT_KEY        = "HELP"    // pochtadan tiket ochiladigan loyiha kaliti
def CHECKLIST_FIELD    = "Checklists"  // Smart Checklist ilovasi o'zi yaratgan maydon nomi
def SCHEMA_KEY         = "KEY"  // Assets obyekt kalitining bosh qismi
def ITEMS_AQL          = 'objectType = "Information System"'   // ichki turlar bilan: objectType IN objectTypeAndChildren("Information System")
def ADMIN_ATTR         = "AdminName"   // tizim admini turgan atribut; bo'sh "" bo'lsa admin yozilmaydi
def HEADER             = ""            // ixtiyoriy sarlavha, masalan "Axborot tizimlari"
def RUN_AS_USER        = ""            // Assets'ni o'qiy oladigan xizmat hisobi (username); bo'sh bo'lsa tiket ochgan odam nomidan ishlaydi
def DEBUG              = false         // Test'da true: natija logga yoziladi
// --------------------------------------------------------------
def MAX_LENGTH = 32767   // Smart Checklist "Checklists" maydonining chegarasi
def TAG = "[assets-smart-checklist]"

def auth = ComponentAccessor.getJiraAuthenticationContext()
def originalUser = auth.getLoggedInUser()
def issueManager = ComponentAccessor.getIssueManager()

try {
    // Event'dagi nusxa eskirgan bo'lishi mumkin, tiket bazadan qayta o'qiladi
    def issue = issueManager.getIssueObject(event.getIssue().getId())
    if (issue?.getProjectObject()?.getKey() != PROJECT_KEY) {
        return
    }

    def fields = ComponentAccessor.getCustomFieldManager().getCustomFieldObjectsByName(CHECKLIST_FIELD)
    if (fields?.size() != 1) {
        log.error("${TAG} '${CHECKLIST_FIELD}' nomli maydon ${fields?.size() ?: 0} ta, 1 ta bo'lishi kerak".toString())
        return
    }
    def field = fields[0]
    if (issue.getCustomFieldValue(field)?.toString()?.trim()) {
        return   // checklist allaqachon bor, ustidan yozilmaydi
    }

    if (RUN_AS_USER) {
        def serviceUser = ComponentAccessor.getUserManager().getUserByName(RUN_AS_USER)
        if (serviceUser == null) {
            log.error("${TAG} foydalanuvchi topilmadi: ${RUN_AS_USER}".toString())
            return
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

    def assetsFacade = { String name ->
        def type = ComponentAccessor.getPluginAccessor().getClassLoader().findClass(
            "com.riadalabs.jira.plugins.insight.channel.external.api.facade." + name)
        ComponentAccessor.getOSGiComponentInstanceOfType(type)
    }
    def objectFacade = assetsFacade("ObjectFacade")
    def attributeFacade = assetsFacade("ObjectTypeAttributeFacade")
    def userManager = ComponentAccessor.getUserManager()

    // Jira hisobi topilsa "@username" (band shu odamga biriktiriladi), topilmasa oddiy ism
    def label = { user, String name -> user?.isActive() ? "@" + user.getUsername() : name }

    // Admin obyektining User turidagi atributidan, u bo'lmasa email'idan Jira hisobi topiladi
    def adminLabels = [:]
    def labelOfAdminObject = { Integer adminId ->
        if (!adminLabels.containsKey(adminId)) {
            def admin = objectFacade.loadObjectBean(adminId)
            def users = []
            def emails = []
            (admin ? objectFacade.findObjectAttributeBeans(adminId) : []).each { attribute ->
                def isUser = attributeFacade.loadObjectTypeAttributeBean(attribute.getObjectTypeAttributeId()).isUser()
                attribute.getObjectAttributeValueBeans().each { value ->
                    def text = value.getValue()?.toString()?.trim()
                    if (isUser && text) {
                        users << userManager.getUserByKey(text)
                    } else if (text ==~ /[^@\s]+@[^@\s]+/) {
                        emails << text
                    }
                }
            }
            if (!users.findAll { it }) {
                def search = ComponentAccessor.getComponent(UserSearchService)
                // Bir email bir nechta hisobga tegishli bo'lsa, taxmin qilinmaydi
                users = emails.collectMany { email ->
                    def found = search.findUsersByEmail(email).toList()
                    found.size() == 1 ? found : []
                }
            }
            adminLabels[adminId] = admin ? label(users.find { it?.isActive() }, admin.getName()) : null
        }
        adminLabels[adminId]
    }
    def adminsOf = { object ->
        if (!ADMIN_ATTR) {
            return []
        }
        try {
            def attribute = objectFacade.loadObjectAttributeBean(object.getId(), ADMIN_ATTR)
            return (attribute?.getObjectAttributeValueBeans() ?: []).collect { value ->
                def adminId = value.getReferencedObjectBeanId()
                if (adminId != null) {
                    return labelOfAdminObject(adminId)
                }
                def text = value.getValue()?.toString()
                def user = text ? userManager.getUserByKey(text) : null
                text ? label(user, user?.getDisplayName() ?: text) : null
            }.findAll { it }.unique()
        } catch (Exception e) {
            // Admin o'qilmasa ham tizim ro'yxatda qoladi
            log.error("${TAG} ${object.getObjectKey()}: ${ADMIN_ATTR} o'qilmadi: ${e}".toString())
            return []
        }
    }

    // Boshqa schema'da shu nomli object type bo'lsa, uning obyektlari ro'yxatga aralashmasligi uchun kalit tekshiriladi.
    // Qator uzilishi yangi band ochib yuboradi, [ ] esa status deb o'qiladi.
    def items = objects.findAll { it.getObjectKey().startsWith(SCHEMA_KEY + "-") }.collect { object ->
        def (mentions, names) = adminsOf(object).split { it.startsWith("@") }
        def text = object.getName().trim() + (names ? " (admin: ${names.join(', ')})" : "") +
            mentions.collect { " " + it }.join("")
        text.replaceAll(/\s+/, " ").replace("[", "\\[").replace("]", "\\]")
    }.sort { it.toLowerCase() }

    if (!items) {
        log.error("${TAG} Assets 0 ta band qaytardi (schema ${SCHEMA_KEY}, AQL: ${ITEMS_AQL}, user: ${auth.getLoggedInUser()?.getName()})".toString())
        return
    }

    def lines = items.collect { "- " + it }
    if (HEADER) {
        lines.add(0, "# " + HEADER)
    }
    def checklist = lines.join("\n")
    if (checklist.length() > MAX_LENGTH) {
        log.error("${TAG} checklist ${checklist.length()} belgi, chegara ${MAX_LENGTH}; yozilmadi".toString())
        return
    }

    issue.setCustomFieldValue(field, checklist)
    // Event yuborilmaydi: ortiqcha email va boshqa avtomatlashtirishlar ishga tushmaydi. Shuning uchun indeks qo'lda yangilanadi
    issueManager.updateIssue(auth.getLoggedInUser() ?: event.getUser(), issue, EventDispatchOption.DO_NOT_DISPATCH, false)
    ComponentAccessor.getComponent(IssueIndexingService).reIndex(issue)
    if (DEBUG) {
        log.warn("${TAG} ${issue.getKey()}: ${items.size()} ta band yozildi:\n${checklist}".toString())
    }
} catch (Throwable e) {
    log.error("${TAG} ${event.getIssue()?.getKey()}: xato: ${e}".toString(), e)
} finally {
    if (RUN_AS_USER) {
        auth.setLoggedInUser(originalUser)
    }
}
