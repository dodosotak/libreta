"""Builds docs/Libreta-prirucka.pdf – the user manual of Libreta (Slovak). Needs reportlab; fonts from Windows.

    python docs/make_prirucka.py
"""
from pathlib import Path

from reportlab.lib import colors
from reportlab.lib.enums import TA_LEFT
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.lib.units import mm
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import (
    BaseDocTemplate, Frame, KeepTogether, ListFlowable, ListItem, PageBreak, PageTemplate, Paragraph, Spacer, Table,
    TableStyle,
)
from reportlab.platypus.tableofcontents import TableOfContents

VERSION = "1.32"
DATE = "december 2026"
OUT = Path(__file__).with_name("Libreta-prirucka.pdf")

FONTS = Path("C:/Windows/Fonts")
pdfmetrics.registerFont(TTFont("UI", str(FONTS / "segoeui.ttf")))
pdfmetrics.registerFont(TTFont("UI-Bold", str(FONTS / "segoeuib.ttf")))
pdfmetrics.registerFont(TTFont("UI-Italic", str(FONTS / "segoeuii.ttf")) if (FONTS / "segoeuii.ttf").exists()
                        else TTFont("UI-Italic", str(FONTS / "segoeui.ttf")))
pdfmetrics.registerFont(TTFont("Sym", str(FONTS / "seguisym.ttf")))
pdfmetrics.registerFontFamily("UI", normal="UI", bold="UI-Bold", italic="UI-Italic", boldItalic="UI-Bold")

BLUE = colors.HexColor("#0B5CAB")
INK = colors.HexColor("#1D2733")
MUTED = colors.HexColor("#5C6670")
LINE = colors.HexColor("#D5DCE4")
TINT = colors.HexColor("#EEF4FB")
WARN = colors.HexColor("#FFF4E5")
WARN_LINE = colors.HexColor("#EF6C00")

body = ParagraphStyle("body", fontName="UI", fontSize=10, leading=14.5, textColor=INK, spaceAfter=5, alignment=TA_LEFT)
small = ParagraphStyle("small", parent=body, fontSize=8.5, leading=11.5, textColor=MUTED)
h1 = ParagraphStyle("h1", parent=body, fontName="UI-Bold", fontSize=19, leading=24, textColor=BLUE, spaceBefore=4, spaceAfter=10)
h2 = ParagraphStyle("h2", parent=body, fontName="UI-Bold", fontSize=13, leading=17, textColor=INK, spaceBefore=12, spaceAfter=5)
h3 = ParagraphStyle("h3", parent=body, fontName="UI-Bold", fontSize=10.5, leading=14, textColor=BLUE, spaceBefore=8, spaceAfter=3)
cell = ParagraphStyle("cell", parent=body, fontSize=9, leading=12, spaceAfter=0)
cell_head = ParagraphStyle("cell_head", parent=cell, fontName="UI-Bold", textColor=colors.white)
toc1 = ParagraphStyle("toc1", parent=body, fontName="UI-Bold", fontSize=11, leading=18, leftIndent=0)
toc2 = ParagraphStyle("toc2", parent=body, fontSize=9.5, leading=14, leftIndent=14, textColor=MUTED)


class Doc(BaseDocTemplate):
    def __init__(self, path):
        super().__init__(str(path), pagesize=A4, leftMargin=20 * mm, rightMargin=20 * mm, topMargin=20 * mm,
                         bottomMargin=18 * mm, title="Libreta – používateľská príručka", author="Libreta",
                         subject=f"Príručka k verzii {VERSION}")
        frame = Frame(self.leftMargin, self.bottomMargin, self.width, self.height, id="f")
        self.addPageTemplates([
            PageTemplate("cover", frames=[frame], onPage=cover_page),
            PageTemplate("page", frames=[frame], onPage=normal_page),
        ])

    def handle_documentBegin(self):
        self._n = 0
        super().handle_documentBegin()

    def afterFlowable(self, flowable):
        if isinstance(flowable, Paragraph) and flowable.style.name in ("h1", "h2"):
            level = 0 if flowable.style.name == "h1" else 1
            text = flowable.getPlainText()
            self._n = getattr(self, "_n", 0) + 1
            key = f"k{self._n}"
            self.canv.bookmarkPage(key)
            self.canv.addOutlineEntry(text, key, level=level, closed=level > 0)
            self.notify("TOCEntry", (level, text, self.page, key))


def cover_page(canv, doc):
    w, h = A4
    canv.saveState()
    canv.setFillColor(BLUE)
    canv.rect(0, h - 95 * mm, w, 95 * mm, fill=1, stroke=0)
    canv.setFillColor(colors.white)
    canv.setFont("UI-Bold", 40)
    canv.drawString(20 * mm, h - 55 * mm, "Libreta")
    canv.setFont("UI", 15)
    canv.drawString(20 * mm, h - 68 * mm, "Používateľská príručka")
    canv.setFont("UI", 10)
    canv.drawString(20 * mm, h - 80 * mm, f"Verzia aplikácie {VERSION}  ·  {DATE}")
    canv.restoreState()


def normal_page(canv, doc):
    w, h = A4
    canv.saveState()
    canv.setStrokeColor(LINE)
    canv.line(20 * mm, h - 13 * mm, w - 20 * mm, h - 13 * mm)
    canv.setFont("UI", 8)
    canv.setFillColor(MUTED)
    canv.drawString(20 * mm, h - 11 * mm, "Libreta – používateľská príručka")
    canv.drawRightString(w - 20 * mm, h - 11 * mm, f"verzia {VERSION}")
    canv.drawRightString(w - 20 * mm, 10 * mm, str(doc.page))
    canv.restoreState()


def p(text, style=body):
    # Segoe UI has no ⚠ and ⋮ – draw them with Segoe UI Symbol.
    for ch in "⚠⋮":
        text = text.replace(ch, f'<font name="Sym">{ch}</font>')
    return Paragraph(text, style)


def bullets(*items, numbered=False):
    return ListFlowable(
        [ListItem(p(t), leftIndent=14, value=None) for t in items],
        bulletType="1" if numbered else "bullet", start=None if numbered else "•",
        bulletFontName="UI-Bold" if numbered else "UI", bulletFontSize=9.5, bulletColor=BLUE, leftIndent=14,
        spaceAfter=6,
    )


def steps(*items):
    return bullets(*items, numbered=True)


def table(head, rows, widths):
    data = [[p(c, cell_head) for c in head]] + [[p(c, cell) for c in r] for r in rows]
    t = Table(data, colWidths=[w * mm for w in widths], repeatRows=1)
    t.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, 0), BLUE),
        ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, TINT]),
        ("LINEBELOW", (0, 0), (-1, -1), 0.4, LINE),
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("LEFTPADDING", (0, 0), (-1, -1), 6), ("RIGHTPADDING", (0, 0), (-1, -1), 6),
        ("TOPPADDING", (0, 0), (-1, -1), 4), ("BOTTOMPADDING", (0, 0), (-1, -1), 5),
    ]))
    return KeepTogether([t, Spacer(1, 8)])


def note(text, warn=False):
    t = Table([[p(text, ParagraphStyle("n", parent=body, spaceAfter=0))]], colWidths=[170 * mm])
    t.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, -1), WARN if warn else TINT),
        ("LINEBEFORE", (0, 0), (0, -1), 3, WARN_LINE if warn else BLUE),
        ("LEFTPADDING", (0, 0), (-1, -1), 10), ("RIGHTPADDING", (0, 0), (-1, -1), 10),
        ("TOPPADDING", (0, 0), (-1, -1), 7), ("BOTTOMPADDING", (0, 0), (-1, -1), 8),
    ]))
    return KeepTogether([t, Spacer(1, 8)])


def build():
    s = []
    # ---------------- cover ----------------
    s += [Spacer(1, 95 * mm)]
    s += [p("Libreta eviduje pracovný čas vodičov, dovolenky a neprítomnosti, pripravuje podklady k mzdám pre "
            "účtovníčku a riadi rozvoz zásielok – od odfotenia nákladného listu cez naplánovanie trasy až po "
            "„Doručené“. Táto príručka popisuje, čo aplikácia robí a ako ju používa každý, kto s ňou pracuje.")]
    s += [Spacer(1, 6)]
    s += [table(["Kto", "Kde používa Libretu", "Čo v nej robí"], [
        ["Vodič", "Android aplikácia alebo web na iPhone", "smeny, voľno, zásielky, trasa, poloha"],
        ["Majiteľ", "Android aplikácia (kancelária)", "všetko: zamestnanci, sadzby, schvaľovanie, zásielky, mzdové podklady"],
        ["Účtovníčka", "web (aj iPhone) alebo Android", "číta mesačný prehľad, sťahuje CSV a PDF podklady"],
        ["Manažér skladu", "web (aj iPhone)", "prehľad, pridáva a upravuje zamestnancov, prideľuje zásielky"],
    ], [32, 58, 80])]
    s += [Spacer(1, 4), p("Obsah", ParagraphStyle("contents", parent=h2))]
    toc = TableOfContents()
    toc.levelStyles = [toc1, toc2]
    toc.dotsMinLevel = 0
    s += [toc]

    from reportlab.platypus.doctemplate import NextPageTemplate
    s += [NextPageTemplate("page"), PageBreak()]

    # ---------------- 1 ----------------
    s += [p("1. Inštalácia a prihlásenie", h1)]
    s += [p("Android", h2)]
    s += [p("Aplikáciu dostanete od majiteľa – pozvánkou cez Firebase App Distribution (e-mail s odkazom) alebo ako "
            "súbor <b>Libreta-x.y.apk</b>. Pri prvej inštalácii súboru Android požiada o povolenie inštalovať aplikácie "
            "z tohto zdroja – povoľte ho. Nové verzie sa inštalujú rovnako, údaje ostávajú.")]
    s += [p("iPhone (vodiči, účtovníčka, manažér)", h2)]
    s += [steps(
        "V iPhone otvorte <b>Safari</b> (nie Chrome) a choďte na <b>libreta-sklad.web.app</b>.",
        "Dole ťuknite na <b>Zdieľať</b> (štvorček so šípkou hore), vyberte <b>Pridať na plochu</b> a potvrďte <b>Pridať</b>.",
        "Libretu odteraz otvárajte vždy cez ikonu na ploche, nie cez Safari.",
    )]
    s += [p("Prihlásenie", h2)]
    s += [table(["Kto", "Ako sa prihlási"], [
        ["Vodič", "<b>Som vodič</b> → 8-miestny <b>kód</b> od majiteľa → <b>Pripojiť sa</b>. Pri prvom prihlásení vyplní "
                  "svoje telefónne číslo. Na novom telefóne stačí zadať ten istý kód – starý telefón sa odpojí sám."],
        ["Majiteľ", "<b>Kancelária</b> → e-mail a heslo. Úplne prvý účet sa vytvorí tlačidlom <b>Vytvoriť účet majiteľa "
                    "(iba prvýkrát)</b>; potom už ďalší majiteľ vzniknúť nemôže."],
        ["Účtovníčka, manažér", "Účet im vytvorí majiteľ v menu (<b>Účtovníčka</b>, <b>Manažér skladu</b>). Na webe sa "
                                "prihlásia cez <b>Účtovníčka / manažér</b>, v Android aplikácii cez <b>Kancelária</b>."],
    ], [38, 132])]

    # ---------------- 2 ----------------
    s += [PageBreak(), p("2. Vodič", h1)]
    s += [p("Smena", h2)]
    s += [steps(
        "Na začiatku práce ťuknite <b>Začať</b>. Vyberte, či ide o <b>dennú</b> alebo <b>nočnú</b> smenu (povinné – "
        "podľa toho sa počíta mzda). Ak idete s autom, vyberte vozidlo a zadajte stav tachometra.",
        "Na konci ťuknite <b>Ukončiť</b>; ak ste išli s autom, zadajte km na konci.",
        "Dole vidíte svoje smeny a hodiny za mesiac; šípkami ‹ › prepínate mesiace.",
    )]
    s += [note("Ak smena beží dlhšie ako 12 hodín, telefón pripomenie, že ju treba ukončiť. Zabudnutú smenu "
               "doplníte tlačidlom <b>Doplniť zabudnutú smenu</b> (deň, čas od–do, denná/nočná). Takto doplnená smena "
               "je v prehľade označená, aby ju majiteľ videl.")]
    s += [note("Ak ste smenu zabudli ukončiť, ťuknite <b>Ukončiť</b> a potom <b>Skončil som skôr</b> a zadajte skutočný "
               "čas. Čas už zapísanej smeny opravíte ťuknutím na ňu v zozname (kým majiteľ mesiac neuzavrie). "
               "Majiteľ vidí pôvodný aj nový čas. Smenu, ktorá v zozname nemá byť (začatá omylom, zapísaná dvakrát), "
               "tam aj <b>vymažete</b>.")]
    s += [p("Voľno", h2)]
    s += [p("Tlačidlo <b>Požiadať o dovolenku / lekára</b>: dovolenka (dni od–do), lekár alebo sprevádzanie k lekárovi "
            "(aj na hodiny). Žiadosť čaká, kým ju majiteľ schváli alebo zamietne; čakajúcu žiadosť môžete sami "
            "zrušiť. Brigádnici dovolenku ani lekára v aplikácii nemajú.")]
    s += [p("Zásielky", h2)]
    s += [p("Tlačidlo <b>Zásielky</b> ukazuje <b>vaše</b> zásielky na ceste a <b>voľné</b> zásielky, ktoré si môže vziať "
            "ktokoľvek. Zásielky iných vodičov nevidíte. Na konci zoznamu sú zásielky, ktoré vám majiteľ "
            "<b>naplánoval na ďalšie dni</b>.")]
    s += [bullets(
        "<b>Beriem</b> – voľná zásielka je odteraz vaša. Keby ju v tej istej chvíli vzal iný vodič, aplikácia povie kto.",
        "<b>Doručené</b> – zásielka zmizne z vášho zoznamu (u majiteľa ostáva). Ťukli ste omylom? Hneď dole je "
        "<b>Vrátiť</b>, neskôr (do 24 hodín) v menu ⋮ <b>Vrátiť doručenú</b>, na webe pod zoznamom zásielok.",
        "<b>Zavolať</b> príjemcovi, <b>Navigovať</b> na adresu v Google Mapách.",
    )]
    s += [p("Odfotenie nákladného listu (Android)", h2)]
    s += [steps(
        "V Zásielkach ťuknite na tlačidlo s fotoaparátom → <b>Odfotiť papier</b> (alebo vyberte fotku z galérie). "
        "Fotte zblízka, rovno zhora a pri dobrom svetle – celý riadok „Príjemca“ musí byť čitateľný.",
        "Text sa prečíta priamo v telefóne (fotka sa nikam neposiela). Ukáže sa zoznam zásielok: zaškrtnite, ktoré "
        "pridať, ťuknutím opravíte adresu alebo telefón. Chýba nejaká? <b>Ďalšia strana</b> a odfoťte papier znova – "
        "pridajú sa len chýbajúce. Zásielky, ktoré už v aplikácii sú, sú odškrtnuté.",
        "<b>Naplánovať trasu</b> – aplikácia nájde adresy na mape a vypočíta najlepšie poradie (kap. 6).",
        "Otvorí sa <b>Skontrolujte trasu</b>: mapa s očíslovanými zastávkami (pozri nižšie).",
        "Tlačidlom dole (<b>Pridať do zásielok</b>) sa zásielky uložia ako vaše, v tomto poradí, aj s telefónmi "
        "príjemcov, a otvorí sa trasa na mape.",
    )]
    s += [p("Skontrolujte trasu", h3)]
    s += [table(["Na mape", "Čo to znamená / čo urobiť"], [
        ["modrý špendlík s číslom", "adresa sa našla; číslo = poradie v trase"],
        ["<font color='#EF6C00'><b>oranžový</b></font> špendlík", "našla sa len obec, nie ulica – <b>podržte špendlík a "
                                                                   "potiahnite</b> ho na správne miesto"],
        ["zelený „Štart“ / „Sklad“", "odkiaľ trasa začína (váš telefón alebo sklad)"],
        ["⚠ Nenájdené na mape", "adresu opravte cez <b>Zoznam</b>; inak sa zásielka zaradí na koniec"],
        ["⚠ Poradie je len odhad", "služba ciest neodpovedala – poradie je vypočítané podľa vzdušnej čiary"],
    ], [52, 118])]
    s += [p("Po každom posunutí špendlíka alebo oprave adresy sa trasa prepočíta. Ručne posunuté a nájdené miesta si "
            "aplikácia zapamätá – keď príde ten istý zákazník znova, bude hneď na správnom mieste.")]
    s += [p("Trasa na mape", h2)]
    s += [bullets(
        "Otvorí sa tlačidlom <b>Moja trasa</b>. Zastávky sú očíslované v poradí jazdy, prvá je červená, modrá bodka ste vy.",
        "Ťuknutie na zastávku: <b>Navigovať</b>, <b>Zavolať</b>, <b>Doručené</b>.",
        "<b>Navigovať celú trasu</b> pošle zastávky do Google Máp. Google Mapy berú najviac 10 zastávok – ďalšie "
        "prídu na rad po doručení prvých.",
        "<b>Prepočítať</b> naplánuje zvyšné zastávky znova od miesta, kde práve ste (po obchádzke, novej zásielke…).",
    )]
    s += [p("Polohy a volanie kolegom", h2)]
    s += [bullets(
        "<b>Polohy vodičov</b> ukazujú, kde boli kolegovia naposledy (posledných 8 hodín), aj na mape. Odtiaľ môžete "
        "kolegovi alebo majiteľovi zavolať.",
        "<b>Poslať moju polohu</b> pošle vašu polohu raz. <b>Zmazať moju polohu</b> ju odstráni.",
        "Android: prepínač <b>Posielať automaticky počas smeny</b> posiela polohu každých 5 minút, len kým beží smena. "
        "iPhone posiela polohu len ťuknutím.",
    )]
    s += [p("Profil a odhlásenie", h2)]
    s += [p("Menu ⋮ vpravo hore → <b>Môj profil</b> (telefónne číslo) a <b>Odhlásiť sa</b>. Po odhlásení sa dá znova "
            "prihlásiť tým istým kódom.")]

    # ---------------- 3 ----------------
    s += [PageBreak(), p("3. Majiteľ (kancelária)", h1)]
    s += [p("Kancelária má dole päť kariet. Hore v menu ⋮ sú ďalšie nastavenia.")]
    s += [p("Dnes", h2)]
    s += [p("Kto je práve na smene a od kedy (aj smeny začaté z telefónov vodičov). Smenu za vodiča môžete aj začať "
            "alebo ukončiť. Hore sú upozornenia na termíny vozidiel (STK, EK, PZP, kasko, diaľničná známka) – prešlé a "
            "končiace do mesiaca.")]
    s += [p("Zásielky", h2)]
    s += [bullets(
        "Zásielky pre vybraný deň. Filtre: <b>Moje</b> (tie, ktoré veziete vy), <b>Všetky</b>, <b>Voľné</b> a podľa vodiča.",
        "<b>+</b> pridá zásielku ručne (názov, adresa, poznámka, telefón, deň, kto ju vezie).",
        "<b>Skopírovať z iného dňa</b> – vyberiete zásielky z iného dňa; rovnaké sa druhýkrát nepridajú.",
        "Malé tlačidlo s fotoaparátom – odfotenie nákladného listu (ako u vodiča, kap. 2). Na konci vyberiete "
        "<b>deň</b> (dnes, zajtra alebo iný – dá sa plánovať dopredu) a komu zásielky dať: <b>Ja – idem sám</b> (trasa od vás), <b>vodičovi</b> (trasa od skladu Vodomeračská 1, Košice) "
        "alebo <b>Nikomu – voľné</b>.",
        "Ťuknutím na zásielku ju upravíte alebo pridelíte (<b>Vezie: nikto / ja / vodič / doručená</b>), pri voľnej "
        "tlačidlo <b>Beriem</b>. Pri pridelení sa adresa nájde na mape. Zmenou <b>dňa</b> ju presuniete na iný deň.",
    )]
    s += [p("Zamestnanci", h2)]
    s += [bullets(
        "<b>+</b> pridá zamestnanca: meno, druh (<b>Zamestnanec</b> / <b>Brigádnik</b>), sadzby, telefón, úväzok, "
        "nárok na dovolenku, rok narodenia, <b>Stará sa o dieťa</b>, zostatok dovolenky z výplatnej pásky.",
        "Po uložení dostane zamestnanec <b>8-miestny kód</b> – pošlite mu ho (tlačidlo zdieľať). Týmto kódom sa prihlási.",
        "<b>Aktívny</b> – neaktívny zamestnanec sa nemôže prihlásiť a nie je v zozname Dnes.",
        "<b>Odpojiť telefón</b> – telefón zamestnanca sa odhlási a starý kód prestane platiť; zobrazí sa nový, ktorý mu pošlete.",
        "Ťuknutím na zamestnanca otvoríte jeho smeny a neprítomnosti po mesiacoch; môžete pridať, opraviť alebo "
        "vymazať smenu či neprítomnosť (dovolenka, PN, OČR, náhradné a neplatené voľno, lekár).",
    )]
    s += [p("Dovolenky", h2)]
    s += [p("Čakajúce žiadosti vodičov (dovolenka, lekár) – <b>Schváliť</b> alebo <b>Zamietnuť</b>. Pod nimi zostatky "
            "dovolenky a čerpanie lekára za rok.")]
    s += [p("Mesiac", h2)]
    s += [bullets(
        "Mesačný prehľad všetkých alebo jedného zamestnanca: hodiny, nočná práca, soboty, nedele, sviatky, nadčasy, "
        "neprítomnosti, km a suma.",
        "<b>Export</b>: <b>Podklady k mzdám (PDF pre účtovníčku)</b>, <b>Uložiť / Odoslať CSV (Excel)</b>, "
        "<b>PDF výkazy na podpis</b> (strana na zamestnanca).",
        "<b>Uzavrieť mesiac</b> – aplikácia najprv vypíše, čo treba skontrolovať (neukončené a nezvyčajne dlhé smeny, "
        "čakajúce žiadosti, chýbajúce sadzby); v uzavretom mesiaci nikto nič nezmení (ani vodič doplnením smeny), kým ho majiteľ "
        "znova neotvorí.",
    )]
    s += [p("Menu ⋮", h2)]
    s += [table(["Položka", "Na čo je"], [
        ["Polohy vodičov", "posledné polohy vodičov, mapa, volanie"],
        ["Vozidlá", "vozidlá a ich termíny (STK, EK, PZP, kasko, známka)"],
        ["Účtovníčka", "vytvorenie a odobratie účtu účtovníčky"],
        ["Manažér skladu", "vytvorenie a odobratie účtu manažéra"],
        ["Moje číslo pre vodičov", "vaše číslo, ktoré vodiči vidia pri volaní"],
        ["Som aj vodič…", "ak jazdíte aj vy: prepojí váš záznam vodiča s týmto telefónom – jeho zásielky patria medzi "
                          "„Moje“ a do vašej trasy"],
        ["Trasa na mape", "vaše zásielky na mape (ako Moja trasa u vodiča)"],
        ["Odhlásiť sa", ""],
    ], [45, 125])]

    # ---------------- 4 ----------------
    s += [p("4. Účtovníčka a manažér skladu", h1)]
    s += [p("Účtovníčka", h2)]
    s += [p("Vidí všetko, ale nič nemení. Na webe (aj iPhone) má <b>Mesačný prehľad</b> s filtrom, detail zamestnanca, "
            "zostatky dovolenky a exporty: <b>CSV</b> (rovnaké ako z aplikácie majiteľa), <b>Podklady k mzdám (PDF)</b> "
            "a <b>Výkazy na podpis (PDF)</b>. Na telefóne sa súbor otvorí na zdieľanie, na počítači sa stiahne.")]
    s += [p("Manažér skladu", h2)]
    s += [bullets(
        "vidí to isté čo účtovníčka (aj sumy),",
        "karta <b>Zamestnanci</b>: pridá zamestnanca (s kódom) a upraví jeho údaje a sadzby; zamestnanca nevymaže "
        "a telefón neodpojí,",
        "karta <b>Zásielky</b>: zásielku pridelí aktívnemu vodičovi alebo vráti medzi voľné; zásielky nepridáva, "
        "nemaže a neoznačuje ako doručené,",
        "smeny, neprítomnosti a uzávierky mesiacov nemení.",
    )]

    # ---------------- 5 ----------------
    s += [PageBreak(), p("5. Ako sa počíta mzda a dovolenka", h1)]
    s += [note("Libreta pripravuje <b>podklady</b> k mzdám. Čistú mzdu a výplatné pásky počíta mzdový program účtovníčky.")]
    s += [p("Suma za smeny", h2)]
    s += [table(["Kto", "Smena", "Výpočet"], [
        ["Zamestnanec", "denná", "pevná <b>denná suma (fix)</b> – raz za deň, bez ohľadu na počet hodín a koniec smeny"],
        ["Zamestnanec s dennou smenou platenou za hodinu", "denná", "každá hodina smeny × <b>denná sadzba</b> (€/h)"],
        ["Zamestnanec", "nočná", "každá hodina smeny × <b>nočná sadzba</b> (€/h)"],
        ["Brigádnik", "akákoľvek", "všetky hodiny × <b>hodinová sadzba</b>"],
    ], [32, 28, 110])]
    s += [p("Či je smena denná alebo nočná, vyberá vodič pri jej začatí. Pri starších smenách, kde sa to ešte "
            "nevyberalo, rozhoduje čas začiatku (5:00–16:59 denná, inak nočná). Ak zamestnancovi chýba denná alebo "
            "nočná sadzba, aplikácia upozorní a za také smeny počíta 0 €.")]
    s += [p("<b>Zmena sadzby.</b> Pri uložení novej sadzby vyberiete, od ktorého dňa platí. Smeny spred tohto dňa ostanú "
            "spočítané starou sadzbou. Možnosť <b>Oprava chyby</b> prepočíta aj staršie mesiace – použite ju len pri preklepe. "
            "Ak by zmena zasiahla uzavretý mesiac, aplikácia sa opýta ešte raz.")]
    s += [table(["Príklad (fix 110 €, noc 10 €/h, brigádnik 8 €/h)", "Suma"], [
        ["Zamestnanec, denná 6:00–18:00", "110,00 €"],
        ["Zamestnanec, dve denné smeny v ten istý deň", "110,00 € (fix raz za deň)"],
        ["Zamestnanec, nočná 22:00–6:00 (8 h)", "80,00 €"],
        ["Zamestnanec, denná 6:00–18:00 + nočná 19:00–23:00", "110 € + 4 h × 10 € = 150,00 €"],
        ["Brigádnik 14:00–20:00", "6 h × 8 € = 48,00 €"],
    ], [110, 60])]
    s += [p("Pre účtovníčku", h2)]
    s += [p("Podklady osobitne vykazujú nočnú prácu 22:00–6:00, soboty, nedele, sviatky a <b>nadčasy nad 8 hodín v jednej "
            "smene</b> (každá smena zvlášť), neprítomnosti a najazdené km.")]
    s += [p("Dovolenka a lekár", h2)]
    s += [bullets(
        "Ročný nárok na dovolenku je podľa karty zamestnanca; automaticky <b>25 dní</b>, ak v danom roku dovŕši 33 rokov "
        "alebo sa stará o dieťa.",
        "Zostatok sa počíta od zostatku z poslednej výplatnej pásky (ku dátumu, ktorý zadáte); prázdne = celý ročný "
        "nárok od 1. januára.",
        "Lekár a sprevádzanie k lekárovi: každé 7 dní ročne, dá sa čerpať aj po hodinách.",
        "Brigádnik nemá dovolenku ani lekára.",
    )]

    # ---------------- 6 ----------------
    s += [p("6. Ako sa plánuje trasa", h1)]
    s += [steps(
        "<b>Začiatok</b>: kde je telefón (keď idete sami), inak sklad na Vodomeračskej 1 v Košiciach.",
        "<b>Adresy na mape</b>: najprv zapamätané miesto (ručne posunuté má prednosť), potom vyhľadávač v telefóne, "
        "potom OpenStreetMap. Prijme sa len výsledok, kde sa naozaj našla ulica alebo dom, do 20 km od obce. Inak sa "
        "zastávka dá do stredu obce a je oranžová.",
        "<b>Časy jazdy</b> medzi zastávkami po cestách (služba OSRM, bez dopravy). Keď neodpovie ani na druhý pokus, "
        "odhadnú sa podľa vzdušnej čiary a aplikácia na to upozorní.",
        "<b>Poradie</b>: hľadá sa také, aby bola posledná zastávka hotová čo najskôr. Ráta sa jazda, 10 minút na "
        "zastávke, čakanie na začiatok časového okna a meškanie po jeho konci (minúta meškania = 5 minút jazdy). "
        "Do 9 zastávok sa vyskúšajú všetky poradia; pri viac zastávkach sa poradie hľadá z viacerých začiatkov a "
        "postupne vylepšuje.",
    )]
    s += [note("Trasa končí pri poslednej zastávke – návrat do skladu sa nepočíta. Trasa naplánovaná vopred (na iný "
               "deň) začína o 7:00; dnešná trasa teraz, najskôr o 7:00.")]

    # ---------------- 7 ----------------
    s += [p("7. Údaje a náklady", h1)]
    s += [bullets(
        "Údaje sú v databáze Google Firebase (Európa). Každý vidí len to, čo potrebuje: vodič vlastné smeny a "
        "zásielky + voľné, účtovníčka a manažér prehľady, majiteľ všetko.",
        "Zásielky (adresy a telefóny príjemcov) vidí len kancelária a telefóny aktívnych vodičov. Po <b>90 dňoch</b> sa "
        "samy natrvalo vymažú – urobí to aplikácia majiteľa pri otvorení.",
        "Fotka nákladného listu sa nikam neposiela – text sa číta v telefóne a fotka z aplikácie sa hneď potom zmaže. Na hľadanie adries a ciest sa posiela "
        "len adresa a súradnice, nie mená ani telefóny.",
        "Polohy vodičov sa posielajú len počas smeny (alebo ťuknutím) a zobrazujú sa 8 hodín; staršie ako deň "
        "sa vymažú.",
        "Aplikácia používa len bezplatné služby. V Google Cloud je nastavené upozornenie e-mailom, keby útrata "
        "prekročila 0,50 € za mesiac.",
    )]

    # ---------------- 8 ----------------
    s += [p("8. Keď niečo nejde", h1)]
    s += [table(["Problém", "Riešenie"], [
        ["Aplikácia chce znova kód", "zadajte ten istý kód od majiteľa"],
        ["Nový telefón", "nainštalujte Libretu a zadajte svoj kód – starý telefón sa odpojí sám"],
        ["Zobrazí sa chyba", "skontrolujte internet; ak chyba ostane, odfoťte ju a pošlite majiteľovi"],
        ["Hárok sa neprečíta", "fotte zbližša, rovno a pri svetle; prvé čítanie môže čakať na stiahnutie "
                               "(Služby Google Play) – pripojte sa na internet"],
        ["Zastávka je na zlom mieste", "v Skontrolujte trasu podržte špendlík a potiahnite ho; miesto sa zapamätá"],
        ["Trasa nie je najkratšia", "skontrolujte časové okná a oranžové špendlíky; trasa nepočíta návrat do skladu"],
        ["Mapa je čierna", "kľúč Google Máp musí mať povolené „Maps SDK for Android“ (Google Cloud → Credentials)"],
        ["Nemôžem nič zmeniť v mesiaci", "mesiac je uzavretý – majiteľ ho musí otvoriť"],
    ], [52, 118])]
    s += [Spacer(1, 10), p(f"Príručka k verzii {VERSION}. Zdroj: docs/make_prirucka.py v repozitári.", small)]
    return s


if __name__ == "__main__":
    Doc(OUT).multiBuild(build())
    print(OUT)
