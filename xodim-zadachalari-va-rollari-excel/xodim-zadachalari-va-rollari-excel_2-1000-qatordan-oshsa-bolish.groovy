/*
 * Xodimning ism-familiyasi yoki username'i orqali u qatnashgan hamma zadachalar va rollarini Excel'ga chiqarish.
 * ScriptRunner > Script Console. EMPLOYEE qatoriga xodimni yozib, Run bosing.
 * Faqat o'qiydi: Jira'da hech narsani o'zgartirmaydi, serverga fayl yozmaydi, internetga chiqmaydi.
 * Natija: ekrandagi jadval va Excel (.xlsx) fayl havolasi. Qatorlar 1000 tadan oshsa, bir nechta teng faylga
 * bo'linadi, har birining o'z havolasi bo'ladi, ekranda esa faqat birinchi 100 qator ko'rsatiladi.
 * Script Console'da havola bosilganda yuklanmasa, shu papkadagi 3-excel-yuklab-olish-endpoint variantini ishlating.
 */
import com.atlassian.jira.bc.issue.search.SearchService
import com.atlassian.jira.bc.user.search.UserSearchParams
import com.atlassian.jira.bc.user.search.UserSearchService
import com.atlassian.jira.component.ComponentAccessor
import com.atlassian.jira.web.bean.PagerFilter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

def EMPLOYEE  = "Familiya Ism"   // ism va familiya yoki aniq username
def JQL_LIMIT = ""               // ixtiyoriy chegara, masalan: project = HELP AND created >= "2026-01-01"
def PAGE_SIZE = 500
def ROWS_PER_FILE = 1000         // bitta Excel fayldagi eng ko'p qator
def PREVIEW_ROWS = 100           // natija bo'linganda ekranda ko'rinadigan qatorlar

def html = { Object text ->
    String.valueOf(text == null ? "" : text).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")
}
def htmlTable = { List<String> header, List<List> rows ->
    "<table class='aui'><thead><tr>" + header.collect { "<th>${html(it)}</th>" }.join("") + "</tr></thead><tbody>" +
        rows.collect { row -> "<tr>" + row.collect { "<td>${html(it)}</td>" }.join("") + "</tr>" }.join("") + "</tbody></table>"
}

// 1. Xodimni topish. Bir xil ismli bir necha kishi chiqsa, taxmin qilinmaydi: ro'yxat ko'rsatiladi.
def employee = ComponentAccessor.getUserManager().getUserByName(EMPLOYEE.trim())
if (employee == null) {
    def words = EMPLOYEE.toLowerCase().split(/\s+/).findAll { it }
    if (!words) {
        return "EMPLOYEE bo'sh: xodimning ism-familiyasini yoki username'ini yozing"
    }
    def params = UserSearchParams.builder().allowEmptyQuery(false).includeActive(true).includeInactive(true).build()
    def userSearch = ComponentAccessor.getComponent(UserSearchService)
    // Har bir so'z alohida qidiriladi, shuning uchun "Ism Familiya" va "Familiya Ism" bir xil ishlaydi
    def found = words.collectMany { userSearch.findUsers(it, params) }.unique { it.getKey() }.findAll { user ->
        def text = "${user.getDisplayName()} ${user.getUsername()}".toLowerCase()
        words.every { text.contains(it) }
    }
    if (!found) {
        return "<p>${html(EMPLOYEE)}: xodim topilmadi. Aniq username'ini yozib ko'ring.</p>".toString()
    }
    if (found.size() > 1) {
        return "<p>Bir nechta xodim topildi. Keraklisining username'ini EMPLOYEE'ga yozib, qayta ishga tushiring.</p>" +
            htmlTable(["Username", "Ism", "Email", "Faol"], found.collect {
                [it.getUsername(), it.getDisplayName(), it.getEmailAddress(), it.isActive() ? "ha" : "yo'q"]
            })
    }
    employee = found[0]
}

// 2. Har bir rol uchun JQL. Ro'yxatdagi birinchi ishlagan variant olinadi.
def username = employee.getUsername()
def quoted = '"' + username.replace("\\", "\\\\").replace('"', '\\"') + '"'
def roles = [
    ["Ijrochi (assignee)", ["assignee = ${quoted}"]],
    ["Oldingi ijrochi", ["assignee WAS ${quoted}"]],
    ["Muallif (reporter)", ["reporter = ${quoted}"]],
    ["Oldingi muallif", ["reporter WAS ${quoted}"]],
    ["Yaratgan (creator)", ["creator = ${quoted}"]],
    ["Tasdiqlovchi (approver)", ["approval = approver(${quoted})", "approvals = approver(${quoted})"]],
    ["Izoh yozgan", ["issueFunction in commented(${'"by ' + quoted.substring(1)})"]],
    ["Fayl biriktirgan", ["issueFunction in fileAttached(${'"by ' + quoted.substring(1)})"]],
    ["Ish vaqtini yozgan (worklog)", ["worklogAuthor = ${quoted}"]],
    ["Statusni o'zgartirgan", ["status CHANGED BY ${quoted}"]],
    ["Ijrochini o'zgartirgan", ["assignee CHANGED BY ${quoted}"]],
    ["Kuzatuvchi (watcher)", ["watcher = ${quoted}"]],
    ["Ovoz bergan (voter)", ["voter = ${quoted}"]],
]
// Foydalanuvchi tanlanadigan qo'shimcha maydonlar, shu jumladan JSM'dagi Request participants
ComponentAccessor.getCustomFieldManager().getCustomFieldObjects().findAll {
    it.getCustomFieldType()?.getKey() =~ /(?i)userpicker|request-participants/
}.sort { it.getName() }.each {
    roles << ["Maydon: ${it.getName()}", ["cf[${it.getIdAsLong()}] = ${quoted}"]]
}
roles << ["Yangilagan (yaratish, tahrir yoki izoh)", ["issuekey in updatedBy(${quoted})"]]
// Hozirgi ijrochi "WAS" so'rovida ham chiqadi, unga "Oldingi" deb yozilmaydi
def currentRole = ["Oldingi ijrochi": "Ijrochi (assignee)", "Oldingi muallif": "Muallif (reporter)"]

// 3. Qidirish. JQL skriptni ishga tushirgan odamning ruxsatlari bilan ishlaydi.
def searchService = ComponentAccessor.getComponent(SearchService)
def runner = ComponentAccessor.getJiraAuthenticationContext().getLoggedInUser()
def baseUrl = ComponentAccessor.getApplicationProperties().getString("jira.baseurl")
def date = { Date value -> value ? new java.text.SimpleDateFormat("yyyy-MM-dd").format(value) : "" }
def tasks = [:]      // issue id -> [cells, roles]
def summary = []     // [rol, soni, JQL]
def problems = []    // [rol, sabab]

roles.each { role ->
    def name = role[0].toString()
    def errors = []
    def done = role[1].any { clause ->
        def jql = (JQL_LIMIT.trim() ? "(${JQL_LIMIT}) AND " : "") + clause + " ORDER BY key ASC"
        try {
            def parsed = searchService.parseQuery(runner, jql)
            if (!parsed.isValid()) {
                errors << parsed.getErrors().getErrorMessages().join("; ")
                return false
            }
            def messages = searchService.validateQuery(runner, parsed.getQuery())
            if (messages.hasAnyErrors()) {
                errors << messages.getErrorMessages().join("; ")
                return false
            }
            def found = [:]
            def start = 0
            def total = 0
            while (true) {
                def result = searchService.search(runner, parsed.getQuery(), new PagerFilter(start, PAGE_SIZE))
                def page = result.getResults()
                total = result.getTotal()
                page.each { found[it.getId()] = it }
                start += PAGE_SIZE
                if (!page || start >= total) {
                    break
                }
            }
            if (found.size() < total) {
                problems << [name, "to'liq emas: ${total} tadan ${found.size()} tasi olindi".toString()]
            }
            def count = 0
            found.each { id, issue ->
                if (currentRole[name] && tasks[id]?.roles?.contains(currentRole[name])) {
                    return
                }
                if (!tasks.containsKey(id)) {
                    tasks[id] = [roles: [], cells: [
                        issue.getKey(), issue.getProjectObject()?.getName(), issue.getIssueType()?.getName(), issue.getSummary(),
                        issue.getStatus()?.getName(), date(issue.getCreated()), date(issue.getUpdated()),
                        "${baseUrl}/browse/${issue.getKey()}".toString()]]
                }
                tasks[id].roles << name
                count++
            }
            summary << [name, count, jql.toString()]
            return true
        } catch (Exception e) {
            errors << e.toString()
            return false
        }
    }
    if (!done) {
        problems << [name, "tekshirilmadi: ${errors.join(' | ')}".toString()]
    }
}

def header = ["Kalit", "Rollari", "Loyiha", "Turi", "Sarlavha", "Status", "Yaratilgan", "Yangilangan", "Havola"]
def rows = tasks.values().collect { [it.cells[0], it.roles.join("; ")] + it.cells.drop(1) }.sort { a, b ->
    def (projectA, numberA) = a[0].tokenize("-")
    def (projectB, numberB) = b[0].tokenize("-")
    projectA <=> projectB ?: numberA.toLong() <=> numberB.toLong()
}
def summaryRows = [["Xodim", "${employee.getDisplayName()} (${username})".toString(), ""], ["Jami zadacha", rows.size(), ""],
                   ["", "", ""], ["Rol", "Soni", "JQL"]] + summary
if (problems) {
    summaryRows += [["", "", ""], ["Diqqat: to'liq tekshirilmagan rollar", "", ""]] + problems.collect { [it[0], it[1], ""] }
}

// 4. Excel fayl xotirada yig'iladi, qo'shimcha kutubxona kerak emas
def xml = { Object text -> html(String.valueOf(text == null ? "" : text).replaceAll(/[^\t\n\r\x{20}-\x{D7FF}\x{E000}-\x{FFFD}\x{10000}-\x{10FFFF}]/, "")) }
def sheet = { List<List> data, List<Integer> widths, boolean table ->
    def lastColumn = (char) (64 + widths.size())
    '<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">' +
        (table ? '<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>' : '') +
        '<cols>' + widths.withIndex(1).collect { width, i -> "<col min=\"${i}\" max=\"${i}\" width=\"${width}\" customWidth=\"1\"/>" }.join("") + '</cols><sheetData>' +
        data.collect { row ->
            "<row>" + row.collect {
                it instanceof Number ? "<c><v>${it}</v></c>" : "<c t=\"inlineStr\"><is><t xml:space=\"preserve\">${xml(it)}</t></is></c>"
            }.join("") + "</row>"
        }.join("") + '</sheetData>' + (table ? "<autoFilter ref=\"A1:${lastColumn}${data.size()}\"/>" : "") + '</worksheet>'
}
def relationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
def packageNs = "http://schemas.openxmlformats.org/package/2006"
def contentType = "application/vnd.openxmlformats-officedocument.spreadsheetml"
def buildFile = { List<List> part, List<List> partSummary ->
    def files = [
        "[Content_Types].xml": "<Types xmlns=\"${packageNs}/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Override PartName=\"/xl/workbook.xml\" ContentType=\"${contentType}.sheet.main+xml\"/>" +
            [1, 2].collect { "<Override PartName=\"/xl/worksheets/sheet${it}.xml\" ContentType=\"${contentType}.worksheet+xml\"/>" }.join("") + "</Types>",
        "_rels/.rels": "<Relationships xmlns=\"${packageNs}/relationships\"><Relationship Id=\"rId1\" Type=\"${relationships}/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>",
        "xl/workbook.xml": "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"${relationships}\"><sheets>" +
            "<sheet name=\"Zadachalar\" sheetId=\"1\" r:id=\"rId1\"/><sheet name=\"Xulosa\" sheetId=\"2\" r:id=\"rId2\"/></sheets></workbook>",
        "xl/_rels/workbook.xml.rels": "<Relationships xmlns=\"${packageNs}/relationships\">" +
            [1, 2].collect { "<Relationship Id=\"rId${it}\" Type=\"${relationships}/worksheet\" Target=\"worksheets/sheet${it}.xml\"/>" }.join("") + "</Relationships>",
        "xl/worksheets/sheet1.xml": sheet([header] + part, [14, 50, 24, 18, 60, 18, 12, 12, 45], true),
        "xl/worksheets/sheet2.xml": sheet(partSummary, [42, 30, 80], false),
    ]
    def bytes = new ByteArrayOutputStream()
    def zip = new ZipOutputStream(bytes)
    files.each { path, content ->
        zip.putNextEntry(new ZipEntry(path.toString()))
        zip.write(content.toString().getBytes("UTF-8"))
        zip.closeEntry()
    }
    zip.close()
    return bytes.toByteArray().encodeBase64().toString()
}

// 5. Qatorlar ko'p bo'lsa, teng qismlarga bo'linadi: 1271 ta qator = 636 + 635
def fileCount = Math.max(1, (rows.size() + ROWS_PER_FILE - 1).intdiv(ROWS_PER_FILE))
def baseName = "xodim-${username.replaceAll(/[^A-Za-z0-9._-]/, '_')}-zadachalari"
def from = 0
def links = (1..fileCount).collect { number ->
    def size = rows.size().intdiv(fileCount) + (number <= rows.size() % fileCount ? 1 : 0)
    def part = rows.subList(from, from + size)
    def range = "${from + 1}-${from + size}-qatorlar"
    from += size
    def split = fileCount > 1
    def partSummary = split ? summaryRows.take(2) + [["Shu fayl", "${number}/${fileCount}, ${range}".toString(), ""]] + summaryRows.drop(2) : summaryRows
    def fileName = split ? "${baseName}-${number}.xlsx" : "${baseName}.xlsx"
    def label = split ? "${number}-Excel faylni yuklab olish (${range})" : "Excel faylni yuklab olish"
    "<p><a download=\"${fileName}\" href=\"data:${contentType}.sheet;base64,${buildFile(part, partSummary)}\">${label}</a></p>"
}.join("")
def visibleRows = fileCount > 1 ? rows.take(PREVIEW_ROWS) : rows

return "<p><b>${html(employee.getDisplayName())} (${html(username)})</b>: ${rows.size()} ta zadacha.</p>" + links +
    (problems ? "<p><b>Diqqat, to'liq tekshirilmagan rollar:</b></p>" + htmlTable(["Rol", "Sabab"], problems) : "") +
    htmlTable(["Rol", "Soni", "JQL"], summary) + "<br/>" +
    (fileCount > 1 ? "<p>Ekranda faqat birinchi ${visibleRows.size()} ta qator, hammasi Excel fayllarda.</p>" : "") + htmlTable(header, visibleRows)
