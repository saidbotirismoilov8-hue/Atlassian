/*
 * Sinov: Assets ro'yxatini BITTA mavjud tiketning checklist'iga yozadi. ScriptRunner > Script Console.
 * Faqat checklist'i BO'SH sinov tiketida ishlating. To'ldirilgan checklist'ga tegmaydi, email yubormaydi.
 */
import com.atlassian.jira.component.ComponentAccessor
import com.atlassian.jira.event.type.EventDispatchOption

def ISSUE_KEY  = "HELP-0"   // checklist'i bo'sh sinov tiketi
def SCHEMA_KEY = "KEY"      // Assets obyekt kalitining bosh qismi: o'zingiznikiga almashtiring
def ITEMS_AQL  = 'objectType = "Information System"'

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

// Boshqa schema'da shu nomli object type bo'lsa, uning obyektlari ro'yxatga aralashmasligi uchun kalit tekshiriladi.
// Qator uzilishi yangi band ochib yuboradi, [ ] esa status deb o'qiladi.
def items = objects.findAll { it.getObjectKey().startsWith(SCHEMA_KEY + "-") }
    .collect { it.getName().replaceAll(/\s+/, " ").trim().replace("[", "\\[").replace("]", "\\]") }
    .sort { it.toLowerCase() }

if (!items) {
    return "Assets 0 ta tizim qaytardi, hech narsa yozilmadi"
}

issue.setCustomFieldValue(field, items.collect { "- " + it }.join("\n"))
def user = ComponentAccessor.getJiraAuthenticationContext().getLoggedInUser()
issueManager.updateIssue(user, issue, EventDispatchOption.DO_NOT_DISPATCH, false)
return "${ISSUE_KEY}: ${items.size()} ta tizim yozildi. Tiketni ochib, Smart Checklist panelini tekshiring".toString()
