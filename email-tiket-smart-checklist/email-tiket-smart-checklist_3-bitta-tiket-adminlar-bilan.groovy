/*
 * Sinov: Assets ro'yxatini BITTA mavjud tiketning checklist'iga yozadi. ScriptRunner > Script Console.
 * Faqat checklist'i BO'SH sinov tiketida ishlating. To'ldirilgan checklist'ga tegmaydi, email yubormaydi.
 */
import com.atlassian.jira.bc.user.search.UserSearchService
import com.atlassian.jira.component.ComponentAccessor
import com.atlassian.jira.event.type.EventDispatchOption

def ISSUE_KEY  = "HELP-0"    // checklist'i bo'sh sinov tiketi
def SCHEMA_KEY = "KEY"
def ITEMS_AQL  = 'objectType = "Information System"'
def ADMIN_ATTR = "AdminName"

def adminErrors = []
def issueManager = ComponentAccessor.getIssueManager()
def issue = issueManager.getIssueByCurrentKey(ISSUE_KEY)
if (issue == null) {
    return "${ISSUE_KEY}: tiket topilmadi".toString()
}
def fields = ComponentAccessor.getCustomFieldManager().getCustomFieldObjectsByName("Checklists")
if (fields?.size() != 1) {
    return "Checklists maydoni ${fields?.size() ?: 0} ta, 1 ta bo'lishi kerak".toString()
}
def field = fields[0]
if (issue.getCustomFieldValue(field)?.toString()?.trim()) {
    return "${ISSUE_KEY}: checklist to'ldirilgan, hech narsa yozilmadi. Bo'sh tiketni tanlang".toString()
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
        adminErrors << "${object.getObjectKey()}: ${e}".toString()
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
    return "Assets 0 ta tizim qaytardi, hech narsa yozilmadi"
}

issue.setCustomFieldValue(field, items.collect { "- " + it }.join("\n"))
def user = ComponentAccessor.getJiraAuthenticationContext().getLoggedInUser()
issueManager.updateIssue(user, issue, EventDispatchOption.DO_NOT_DISPATCH, false)
return ("${ISSUE_KEY}: ${items.size()} ta tizim yozildi, ${items.count { it.contains(" @") }} tasi Jira hisobiga biriktirildi, " +
    "${items.count { it.contains("(admin: ") }} tasida admin faqat ism bilan. " +
    "O'qilmagan adminlar: ${adminErrors.size()} ${adminErrors.take(3)}").toString()
