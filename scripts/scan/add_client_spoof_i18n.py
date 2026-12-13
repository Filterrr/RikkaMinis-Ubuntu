#!/usr/bin/env python3
"""Add the [T-client-spoof] string block to every locale file.

Anchor: inserted immediately before </resources>. Each locale gets a real
translation, not a copy of English — a locale file that just repeats the
English text is worse than no file, because it hides the fact that the
string was never localised.

Placeholder discipline: %1$s appears in client_spoof_state_on only, and the
translated string must keep it exactly (Android's positional formatters are
strict about the position index).

Run: python3 scripts/scan/add_client_spoof_i18n.py <repo_root>
"""
import os
import sys

# key -> {locale: translated}
T = {}

def add(key, **kw):
    T[key] = kw

# ── settings entry ────────────────────────────────────────────────
add("settings_client_spoof_title",
    cs="Maskování klienta", de="Client-Tarnung", es="Disfraz de cliente",
    fa="\u0627\u0633\u062a\u062a\u0627\u0631 \u06a9\u0644\u0627\u06cc\u0646\u062a",
    fil="Pagpapanggap ng Kliyente", fr="Déguisement du client",
    hr="Prerušavanje klijenta", hu="Kliens-álcázás",
    **{"in": "Penyamaran Klien"}, it="Travestimento client",
    ja="クライアント偽装", ko="클라이언트 위장", ms="Penyamaran Klien",
    nl="Clientvermoming", pl="Maskowanie klienta", **{"pt-rBR": "Disfarce de cliente"},
    ro="Deghizare client", ru="Маскировка клиента", th="ปลอมตัวเป็นไคลเอนต์",
    tr="İstemci Kılığı", zh="客户端伪装", **{"zh-rTW": "用戶端偽裝"})

add("settings_client_spoof_subtitle",
    cs="Tvařte se jako Codex / Claude Code a další",
    de="Als Codex / Claude Code und andere ausgeben",
    es="Hazte pasar por Codex / Claude Code y otros",
    fa="\u062e\u0648\u062f\u0631\u0627 \u062c\u0627\u06cc Codex / Claude Code \u0648 \u062f\u06cc\u06af\u0631\u0627\u0646 \u062c\u0627 \u0628\u0632\u0646\u06cc\u062f",
    fil="Magpanggap bilang Codex / Claude Code at iba pa",
    fr="Se faire passer pour Codex / Claude Code et d'autres",
    hr="Pretvarajte se da ste Codex / Claude Code i drugi",
    hu="Adja ki magát Codex / Claude Code és társai helyett",
    **{"in": "Menyamar sebagai Codex / Claude Code dan lainnya"},
    it="Fingi di essere Codex / Claude Code e altri",
    ja="Codex / Claude Code などになりすます", ko="Codex / Claude Code 등으로 위장",
    ms="Menyamar sebagai Codex / Claude Code dan lain-lain",
    nl="Doe je voor als Codex / Claude Code en anderen",
    pl="Podszywaj się pod Codex / Claude Code i inne",
    **{"pt-rBR": "Finja ser o Codex / Claude Code e outros"},
    ro="Prefă-te că ești Codex / Claude Code și altele",
    ru="Выдавайте себя за Codex / Claude Code и другие",
    th="ปลอมตัวเป็น Codex / Claude Code และอื่น ๆ",
    tr="Codex / Claude Code ve diğerleri gibi görünün",
    zh="伪装成 Codex / Claude Code 等编程客户端", **{"zh-rTW": "偽裝成 Codex / Claude Code 等程式設計用戶端"})

# ── page title + toggle ───────────────────────────────────────────
add("client_spoof_title",
    cs="Maskování klienta", de="Client-Tarnung", es="Disfraz de cliente",
    fa="\u0627\u0633\u062a\u062a\u0627\u0631 \u06a9\u0644\u0627\u06cc\u0646\u062a",
    fil="Pagpapanggap ng Kliyente", fr="Déguisement du client",
    hr="Prerušavanje klijenta", hu="Kliens-álcázás",
    **{"in": "Penyamaran Klien"}, it="Travestimento client",
    ja="クライアント偽装", ko="클라이언트 위장", ms="Penyamaran Klien",
    nl="Clientvermoming", pl="Maskowanie klienta", **{"pt-rBR": "Disfarce de cliente"},
    ro="Deghizare client", ru="Маскировка клиента", th="ปลอมตัวเป็นไคลเอนต์",
    tr="İstemci Kılığı", zh="客户端伪装", **{"zh-rTW": "用戶端偽裝"})

add("client_spoof_section_toggle",
    cs="Maskování", de="Tarnung", es="Disfraz", fa="\u0627\u0633\u062a\u062a\u0627\u0631",
    fil="Pagpapanggap", fr="Déguisement", hr="Prerušavanje", hu="Álcázás",
    **{"in": "Penyamaran"}, it="Travestimento", ja="偽装", ko="위장",
    ms="Penyamaran", nl="Vermomming", pl="Maskowanie", **{"pt-rBR": "Disfarce"},
    ro="Deghizare", ru="Маскировка", th="การปลอมตัว", tr="Kılık",
    zh="伪装", **{"zh-rTW": "偽裝"})

add("client_spoof_enable",
    cs="Zapnout maskování klienta", de="Client-Tarnung aktivieren",
    es="Activar el disfraz de cliente", fa="\u0641\u0639\u0627\u0644\u200c\u06a9\u0631\u062f\u0646 \u0627\u0633\u062a\u062a\u0627\u0631 \u06a9\u0644\u0627\u06cc\u0646\u062a",
    fil="I-enable ang pagpapanggap ng kliyente",
    fr="Activer le déguisement du client",
    hr="Omogući prerušavanje klijenta", hu="Kliens-álcázás bekapcsolása",
    **{"in": "Aktifkan penyamaran klien"}, it="Attiva il travestimento client",
    ja="クライアント偽装を有効にする", ko="클라이언트 위장 사용",
    ms="Dayakan penyamaran klien", nl="Clientvermoming inschakelen",
    pl="Włącz maskowanie klienta", **{"pt-rBR": "Ativar o disfarce de cliente"},
    ro="Activează deghizarea clientului", ru="Включить маскировку клиента",
    th="เปิดใช้การปลอมตัวเป็นไคลเอนต์", tr="İstemci kılığını etkinleştir",
    zh="启用客户端伪装", **{"zh-rTW": "啟用用戶端偽裝"})

add("client_spoof_state_off",
    cs="Vypnuto — odesílá se vlastní User-Agent aplikace Minis",
    de="Aus — es wird der eigene User-Agent von Minis gesendet",
    es="Desactivado: se envía el User-Agent propio de Minis",
    fa="\u062e\u0627\u0645\u0648\u0634 \u2014 User-Agent \u062e\u0648\u062f Minis \u0627\u0631\u0633\u0627\u0644 \u0645\u06cc\u200c\u0634\u0648\u062f",
    fil="Naka-off — ipinapadala ang sariling User-Agent ng Minis",
    fr="Désactivé — l'User-Agent propre à Minis est envoyé",
    hr="Isključeno — šalje se vlastiti User-Agent aplikacije Minis",
    hu="Kikapcsolva — a Minis saját User-Agentje kerül elküldésre",
    **{"in": "Nonaktif — User-Agent milik Minis yang dikirim"},
    it="Disattivato — viene inviato lo User-Agent di Minis",
    ja="オフ — Minis 自身の User-Agent を送信中", ko="꺼짐 — Minis 자체 User-Agent 전송 중",
    ms="Dimatikan — User-Agent Minis sendiri dihantar",
    nl="Uit — de eigen User-Agent van Minis wordt verzonden",
    pl="Wyłączone — wysyłany jest własny User-Agent aplikacji Minis",
    **{"pt-rBR": "Desativado — o User-Agent próprio do Minis é enviado"},
    ro="Oprit — se trimite User-Agent-ul propriu al Minis",
    ru="Выключено — отправляется собственный User-Agent Minis",
    th="ปิด — กำลังส่ง User-Agent ของ Minis เอง",
    tr="Kapalı — Minis'in kendi User-Agent'ı gönderiliyor",
    zh="关闭 — 正在发送 Minis 自己的 User-Agent", **{"zh-rTW": "關閉 — 正在傳送 Minis 自己的 User-Agent"})

# NOTE: %1$s is load-bearing — keep the exact positional index.
add("client_spoof_state_on",
    cs="Maskováno jako %1$s", de="Getarnt als %1$s", es="Disfrazado como %1$s",
    fa="\u0627\u0633\u062a\u062a\u0627\u0631 \u0628\u0647 \u0639\u0646\u0648\u0627\u0646 %1$s",
    fil="Nagpapanggap bilang %1$s", fr="Déguisé en %1$s",
    hr="Prerušeno kao %1$s", hu="Álcázva mint %1$s",
    **{"in": "Menyamar sebagai %1$s"}, it="Travestito da %1$s",
    ja="%1$s として偽装中", ko="%1$s(으)로 위장 중", ms="Menyamar sebagai %1$s",
    nl="Vermomd als %1$s", pl="Maskowanie jako %1$s",
    **{"pt-rBR": "Disfarçado como %1$s"}, ro="Deghizat ca %1$s",
    ru="Маскировка под %1$s", th="ปลอมตัวเป็น %1$s", tr="%1$s olarak gizleniyor",
    zh="已伪装为 %1$s", **{"zh-rTW": "已偽裝為 %1$s"})

add("client_spoof_toggle_footer",
    cs="Některé brány přeposílání přijímají jen požadavky, které vypadají jako oficiální programovací klient, a vše ostatní odmítají. Maskování dodá požadavkům Minis User-Agent a identifikační hlavičky takového klienta. Váš vlastní API klíč ani tělo požadavku se nemění — mění se jen identita klienta na drátě.",
    de="Manche Relay-Gateways akzeptieren nur Anfragen, die wie ein offizieller Coding-Client aussehen, und lehnen alles andere ab. Die Tarnung versieht die Anfragen von Minis mit dem User-Agent und den Identitäts-Headern eines solchen Clients. Ihr eigener API-Schlüssel und der Anfragetext bleiben unverändert — nur die Client-Identität auf der Leitung ändert sich.",
    es="Algunas pasarelas de retransmisión solo aceptan peticiones que parecen de un cliente de programación oficial y rechazan todo lo demás. El disfraz hace que las peticiones de Minis lleven el User-Agent y las cabeceras de identidad de ese cliente. Tu propia clave de API y el cuerpo de la petición no cambian: solo la identidad del cliente en el cable.",
    fa="\u0628\u0631\u062e\u06cc \u062f\u0631\u0648\u0627\u0632\u0647\u200c\u0647\u0627\u06cc \u0627\u0646\u062a\u0642\u0627\u0644 \u0641\u0642\u0637 \u062f\u0631\u062e\u0648\u0627\u0633\u062a\u200c\u0647\u0627\u06cc\u06cc \u0631\u0627 \u0645\u06cc\u200c\u067e\u0630\u06cc\u0631\u0646\u062f \u06a9\u0647 \u0634\u0628\u06cc\u0647 \u06cc\u06a9 \u06a9\u0644\u0627\u06cc\u0646\u062a \u0628\u0631\u0646\u0627\u0645\u0647\u200c\u0646\u0648\u06cc\u0633\u06cc \u0631\u0633\u0645\u06cc \u0628\u0627\u0634\u0646\u062f. \u0627\u0633\u062a\u062a\u0627\u0631 \u0628\u0627\u0639\u062b \u0645\u06cc\u200c\u0634\u0648\u062f \u062f\u0631\u062e\u0648\u0627\u0633\u062a\u200c\u0647\u0627\u06cc Minis User-Agent \u0648 \u0647\u062f\u0631\u0647\u0627\u06cc \u0634\u0646\u0627\u0633\u0647\u0654 \u0622\u0646 \u06a9\u0644\u0627\u06cc\u0646\u062a \u0631\u0627 \u062f\u0627\u0634\u062a\u0647 \u0628\u0627\u0634\u0646\u062f. \u06a9\u0644\u06cc\u062f API \u0648 \u0628\u062f\u0646\u0647\u0654 \u062f\u0631\u062e\u0648\u0627\u0633\u062a \u0634\u0645\u0627 \u062a\u063a\u06cc\u06cc\u0631 \u0646\u0645\u06cc\u200c\u06a9\u0646\u062f \u2014 \u0641\u0642\u0637 \u0647\u0648\u06cc\u062a \u06a9\u0644\u0627\u06cc\u0646\u062a \u0631\u0648\u06cc \u0633\u06cc\u0645 \u0639\u0648\u0636 \u0645\u06cc\u200c\u0634\u0648\u062f.",
    fil="Ang ilang relay gateway ay tumatanggap lamang ng mga kahilingang mukhang mula sa opisyal na coding client, at tinatanggihan ang lahat ng iba. Ginagawang taglay ng mga kahilingan ng Minis ang User-Agent at mga identity header ng client na iyon ang pagpapanggap. Hindi nagbabago ang iyong sariling API key at ang katawan ng kahilingan — ang pagkakakilanlan ng client sa kawad lang ang nababago.",
    fr="Certaines passerelles de relais n'acceptent que les requêtes qui ressemblent à un client de programmation officiel et rejettent tout le reste. Le déguisement fait porter aux requêtes de Minis l'User-Agent et les en-têtes d'identité de ce client. Votre propre clé d'API et le corps de la requête restent inchangés — seule l'identité du client sur le fil change.",
    hr="Neka relay pristupnici prihvaćaju samo zahtjeve koji izgledaju kao službeni klijent za programiranje i odbijaju sve ostalo. Prerušavanje daje zahtjevima aplikacije Minis User-Agent i identifikacijske zaglavlja tog klijenta. Vaš vlastiti API ključ i tijelo zahtjeva ostaju nepromijenjeni — mijenja se samo identitet klijenta na vezi.",
    hu="Egyes továbbító átjárók csak az olyan kéréseket fogadják el, amelyek hivatalos kódoló kliensnek tűnnek, minden mást elutasítanak. Az álcázás hatására a Minis kérései annak a kliensnek a User-Agentjét és identitásfejléceit hordozzák. A saját API-kulcsa és a kérés törzse változatlan marad — csak a kliens identitása változik a hálózaton.",
    **{"in": "Beberapa gateway relay hanya menerima permintaan yang tampak seperti klien coding resmi, dan menolak yang lain. Penyamaran membuat permintaan Minis membawa User-Agent dan header identitas klien tersebut. Kunci API dan isi permintaan Anda tidak berubah — hanya identitas klien di jaringan yang berubah."},
    it="Alcuni gateway di relay accettano solo richieste che sembrano provenire da un client di programmazione ufficiale e rifiutano tutto il resto. Il travestimento fa sì che le richieste di Minis portino lo User-Agent e le intestazioni di identità di quel client. La tua chiave API e il corpo della richiesta restano invariati: cambia solo l'identità del client sulla rete.",
    ja="一部の中継ゲートウェイは、公式のコーディングクライアントに見えるリクエストだけを受け付け、それ以外は拒否します。偽装すると、Minis のリクエストにそのクライアントの User-Agent と識別ヘッダーが付与されます。あなた自身の API キーとリクエスト本文は変わりません — 回線上で変わるのはクライアントの身元だけです。",
    ko="일부 중계 게이트웨이는 공식 코딩 클라이언트처럼 보이는 요청만 허용하고 나머지는 거부합니다. 위장을 켜면 Minis의 요청에 해당 클라이언트의 User-Agent와 식별 헤더가 실립니다. 사용자의 API 키와 요청 본문은 그대로이며, 회선상에서 바뀌는 것은 클라이언트 신원뿐입니다.",
    ms="Sesetengah gateway relay hanya menerima permintaan yang kelihatan seperti klien pengekodan rasmi, dan menolak yang lain. Penyamaran menjadikan permintaan Minis membawa User-Agent dan pengepala identiti klien tersebut. Kunci API dan badan permintaan anda tidak berubah — hanya identiti klien di rangkaian yang berubah.",
    nl="Sommige relay-gateways accepteren alleen verzoeken die op een officiële codeerclient lijken en weigeren al het andere. Vermomming zorgt dat de verzoeken van Minis de User-Agent en identiteitsheaders van die client meedragen. Je eigen API-sleutel en de aanvraagbody blijven ongewijzigd — alleen de clientidentiteit op de lijn verandert.",
    pl="Niektóre bramy pośredniczące akceptują wyłącznie żądania wyglądające jak oficjalny klient programistyczny, a wszystko inne odrzucają. Maskowanie sprawia, że żądania Minis niosą User-Agent i nagłówki tożsamości tego klienta. Twoje własne klucz API i treść żądania pozostają bez zmian — zmienia się tylko tożsamość klienta w sieci.",
    **{"pt-rBR": "Alguns gateways de retransmissão só aceitam requisições que parecem de um cliente de programação oficial e rejeitam todo o resto. O disfarce faz as requisições do Minis carregarem o User-Agent e os cabeçalhos de identidade desse cliente. Sua própria chave de API e o corpo da requisição não mudam — só a identidade do cliente no fio."},
    ro="Unele gateway-uri de relay acceptă doar cereri care arată ca un client de programare oficial și le resping pe toate celelalte. Deghizarea face ca cererile Minis să poarte User-Agent-ul și antetele de identitate ale acelui client. Cheia dvs. API și corpul cererii rămân neschimbate — se schimbă doar identitatea clientului pe fir.",
    ru="Некоторые шлюзы-посредники принимают только запросы, похожие на официальный клиент для программирования, а всё остальное отклоняют. Маскировка добавляет запросам Minis User-Agent и идентифицирующие заголовки такого клиента. Ваш собственный ключ API и тело запроса не меняются — меняется только идентичность клиента в сети.",
    th="เกตเวย์รีเลย์บางแห่งรับเฉพาะคำขอที่ดูเหมือนมาจากไคลเอนต์เขียนโค้ดอย่างเป็นทางการ และปฏิเสธสิ่งอื่นทั้งหมด การปลอมตัวทำให้คำขอของ Minis มี User-Agent และเฮดเดอร์ระบุตัวตนของไคลเอนต์นั้น คีย์ API และเนื้อหาคำขอของคุณไม่เปลี่ยน — มีเพียงตัวตนของไคลเอนต์บนเครือข่ายที่เปลี่ยน",
    tr="Bazı aktarma ağ geçitleri yalnızca resmi bir kodlama istemcisi gibi görünen istekleri kabul eder, geri kalanını reddeder. Kılık, Minis'in isteklerine o istemcinin User-Agent'ını ve kimlik başlıklarını ekler. Kendi API anahtarınız ve istek gövdesi değişmez — hatta değişen yalnızca istemci kimliğidir.",
    zh="部分中转站只放行看起来像官方编程客户端的请求，其余一律拒绝。伪装会让 Minis 的请求带上那个客户端的 User-Agent 和身份标识头。你自己的 API 密钥和请求正文都不变 —— 变的只是这条连接上的客户端身份。",
    **{"zh-rTW": "部分中轉站只放行看起來像官方程式設計用戶端的請求，其餘一律拒絕。偽裝會讓 Minis 的請求帶上那個用戶端的 User-Agent 和身分識別標頭。你自己的 API 金鑰和請求內文都不變 —— 變的只是這條連線上的用戶端身分。"})

# ── off state ─────────────────────────────────────────────────────
add("client_spoof_off_hint",
    cs="Zapněte přepínač a vyberte klienta, kterého chcete napodobit.",
    de="Schalten Sie den Schalter ein und wählen Sie den Client, der nachgeahmt werden soll.",
    es="Activa el interruptor y elige el cliente que quieres imitar.",
    fa="\u06a9\u0644\u06cc\u062f \u0631\u0627 \u0631\u0648\u0634\u0646 \u06a9\u0646\u06cc\u062f \u0648 \u06a9\u0644\u0627\u06cc\u0646\u062a\u06cc \u0631\u0627 \u06a9\u0647 \u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u06cc\u062f \u0627\u0632 \u0622\u0646 \u062a\u0642\u0644\u06cc\u062f \u06a9\u0646\u06cc\u062f \u0627\u0646\u062a\u062e\u0627\u0628 \u06a9\u0646\u06cc\u062f.",
    fil="I-on ang switch at pumili ng client na gustong tularan.",
    fr="Activez l'interrupteur et choisissez le client à imiter.",
    hr="Uključite prekidač i odaberite klijenta kojeg želite oponašati.",
    hu="Kapcsolja be a kapcsolót, és válassza ki az utánozni kívánt klienst.",
    **{"in": "Nyalakan sakelar dan pilih klien yang ingin ditiru."},
    it="Attiva l'interruttore e scegli il client da imitare.",
    ja="スイッチをオンにして、なりすますクライアントを選んでください。",
    ko="스위치를 켜고 가장할 클라이언트를 선택하세요.",
    ms="Hidupkan suis dan pilih klien yang ingin ditiru.",
    nl="Zet de schakelaar aan en kies de client die je wilt nabootsen.",
    pl="Włącz przełącznik i wybierz klienta, którego chcesz naśladować.",
    **{"pt-rBR": "Ligue o interruptor e escolha o cliente que deseja imitar."},
    ro="Activați comutatorul și alegeți clientul pe care doriți să îl imitați.",
    ru="Включите переключатель и выберите клиента, которого хотите имитировать.",
    th="เปิดสวิตช์แล้วเลือกไคลเอนต์ที่ต้องการเลียนแบบ",
    tr="Anahtarı açın ve taklit etmek istediğiniz istemciyi seçin.",
    zh="打开开关，然后选择要伪装成的客户端。", **{"zh-rTW": "開啟開關，然後選擇要偽裝成的用戶端。"})

add("client_spoof_off_row_title",
    cs="Bez maskování", de="Nicht getarnt", es="Sin disfraz",
    fa="\u0628\u062f\u0648\u0646 \u0627\u0633\u062a\u062a\u0627\u0631",
    fil="Hindi nagpapanggap", fr="Sans déguisement",
    hr="Bez prerušavanja", hu="Álcázás nélkül",
    **{"in": "Tanpa penyamaran"}, it="Nessun travestimento",
    ja="偽装なし", ko="위장 안 함", ms="Tanpa penyamaran",
    nl="Niet vermomd", pl="Bez maskowania",
    **{"pt-rBR": "Sem disfarce"}, ro="Fără deghizare",
    ru="Без маскировки", th="ไม่ปลอมตัว", tr="Kılık yok",
    zh="未伪装", **{"zh-rTW": "未偽裝"})

add("client_spoof_off_row_subtitle",
    cs="Požadavky nesou běžný User-Agent aplikace Minis.",
    de="Anfragen tragen den normalen User-Agent von Minis.",
    es="Las peticiones llevan el User-Agent normal de Minis.",
    fa="\u062f\u0631\u062e\u0648\u0627\u0633\u062a\u200c\u0647\u0627 User-Agent \u0645\u0639\u0645\u0648\u0644\u06cc Minis \u0631\u0627 \u062f\u0627\u0631\u0646\u062f.",
    fil="Taglay ng mga kahilingan ang normal na User-Agent ng Minis.",
    fr="Les requêtes portent l'User-Agent normal de Minis.",
    hr="Zahtjevi nose uobičajeni User-Agent aplikacije Minis.",
    hu="A kérések a Minis szokásos User-Agentjét hordozzák.",
    **{"in": "Permintaan membawa User-Agent normal Minis."},
    it="Le richieste portano il normale User-Agent di Minis.",
    ja="リクエストには通常の Minis の User-Agent が付きます。",
    ko="요청에 일반적인 Minis User-Agent가 실립니다.",
    ms="Permintaan membawa User-Agent biasa Minis.",
    nl="Verzoeken dragen de normale User-Agent van Minis.",
    pl="Żądania niosą zwykły User-Agent aplikacji Minis.",
    **{"pt-rBR": "As requisições carregam o User-Agent normal do Minis."},
    ro="Cererile poartă User-Agent-ul obișnuit al Minis.",
    ru="Запросы несут обычный User-Agent Minis.",
    th="คำขอมี User-Agent ปกติของ Minis",
    tr="İstekler Minis'in normal User-Agent'ını taşır.",
    zh="请求会带上 Minis 正常的 User-Agent。", **{"zh-rTW": "請求會帶上 Minis 正常的 User-Agent。"})

# ── family section headers ────────────────────────────────────────
add("client_spoof_section_anthropic",
    cs="Protokol Anthropic", de="Anthropic-Protokoll", es="Protocolo Anthropic",
    fa="\u067e\u0631\u0648\u062a\u06a9\u0644 Anthropic",
    fil="Protocol ng Anthropic", fr="Protocole Anthropic",
    hr="Protokol Anthropic", hu="Anthropic protokoll",
    **{"in": "Protokol Anthropic"}, it="Protocollo Anthropic",
    ja="Anthropic プロトコル", ko="Anthropic 프로토콜", ms="Protokol Anthropic",
    nl="Anthropic-protocol", pl="Protokół Anthropic",
    **{"pt-rBR": "Protocolo Anthropic"}, ro="Protocol Anthropic",
    ru="Протокол Anthropic", th="โปรโตคอล Anthropic",
    tr="Anthropic protokolü", zh="Anthropic 协议", **{"zh-rTW": "Anthropic 協定"})

add("client_spoof_anthropic_footer",
    cs="Pro koncové body kompatibilní s Claude (/v1/messages).",
    de="Für Claude-kompatible Endpunkte (/v1/messages).",
    es="Para puntos de conexión compatibles con Claude (/v1/messages).",
    fa="\u0628\u0631\u0627\u06cc \u0646\u0642\u0627\u0637 \u067e\u0627\u06cc\u0627\u0646\u06cc \u0633\u0627\u0632\u06af\u0627\u0631 \u0628\u0627 Claude (/v1/messages).",
    fil="Para sa mga endpoint na compatible sa Claude (/v1/messages).",
    fr="Pour les points de terminaison compatibles Claude (/v1/messages).",
    hr="Za krajnje točke kompatibilne s Claudeom (/v1/messages).",
    hu="A Claude-dal kompatibilis végpontokhoz (/v1/messages).",
    **{"in": "Untuk endpoint yang kompatibel dengan Claude (/v1/messages)."},
    it="Per endpoint compatibili con Claude (/v1/messages).",
    ja="Claude 互換のエンドポイント（/v1/messages）向け。",
    ko="Claude 호환 엔드포인트(/v1/messages)용.",
    ms="Untuk titik akhir serasi Claude (/v1/messages).",
    nl="Voor Claude-compatibele endpoints (/v1/messages).",
    pl="Dla punktów końcowych zgodnych z Claude (/v1/messages).",
    **{"pt-rBR": "Para endpoints compatíveis com Claude (/v1/messages)."},
    ro="Pentru endpoint-uri compatibile cu Claude (/v1/messages).",
    ru="Для Claude-совместимых эндпоинтов (/v1/messages).",
    th="สำหรับปลายทางที่เข้ากันได้กับ Claude (/v1/messages)",
    tr="Claude uyumlu uç noktalar için (/v1/messages).",
    zh="用于 Claude 兼容端点（/v1/messages）。", **{"zh-rTW": "用於 Claude 相容端點（/v1/messages）。"})

add("client_spoof_section_openai",
    cs="Protokol OpenAI", de="OpenAI-Protokoll", es="Protocolo OpenAI",
    fa="\u067e\u0631\u0648\u062a\u06a9\u0644 OpenAI", fil="Protocol ng OpenAI",
    fr="Protocole OpenAI", hr="Protokol OpenAI", hu="OpenAI protokoll",
    **{"in": "Protokol OpenAI"}, it="Protocollo OpenAI",
    ja="OpenAI プロトコル", ko="OpenAI 프로토콜", ms="Protokol OpenAI",
    nl="OpenAI-protocol", pl="Protokół OpenAI", **{"pt-rBR": "Protocolo OpenAI"},
    ro="Protocol OpenAI", ru="Протокол OpenAI", th="โปรโตคอล OpenAI",
    tr="OpenAI protokolü", zh="OpenAI 协议", **{"zh-rTW": "OpenAI 協定"})

add("client_spoof_openai_footer",
    cs="Pro koncové body kompatibilní s OpenAI (/v1/chat/completions a /v1/responses).",
    de="Für OpenAI-kompatible Endpunkte (/v1/chat/completions und /v1/responses).",
    es="Para puntos de conexión compatibles con OpenAI (/v1/chat/completions y /v1/responses).",
    fa="\u0628\u0631\u0627\u06cc \u0646\u0642\u0627\u0637 \u067e\u0627\u06cc\u0627\u0646\u06cc \u0633\u0627\u0632\u06af\u0627\u0631 \u0628\u0627 OpenAI (/v1/chat/completions \u0648 /v1/responses).",
    fil="Para sa mga endpoint na compatible sa OpenAI (/v1/chat/completions at /v1/responses).",
    fr="Pour les points de terminaison compatibles OpenAI (/v1/chat/completions et /v1/responses).",
    hr="Za krajnje točke kompatibilne s OpenAI-jem (/v1/chat/completions i /v1/responses).",
    hu="Az OpenAI-jal kompatibilis végpontokhoz (/v1/chat/completions és /v1/responses).",
    **{"in": "Untuk endpoint yang kompatibel dengan OpenAI (/v1/chat/completions dan /v1/responses)."},
    it="Per endpoint compatibili con OpenAI (/v1/chat/completions e /v1/responses).",
    ja="OpenAI 互換のエンドポイント（/v1/chat/completions と /v1/responses）向け。",
    ko="OpenAI 호환 엔드포인트(/v1/chat/completions 및 /v1/responses)용.",
    ms="Untuk titik akhir serasi OpenAI (/v1/chat/completions dan /v1/responses).",
    nl="Voor OpenAI-compatibele endpoints (/v1/chat/completions en /v1/responses).",
    pl="Dla punktów końcowych zgodnych z OpenAI (/v1/chat/completions i /v1/responses).",
    **{"pt-rBR": "Para endpoints compatíveis com OpenAI (/v1/chat/completions e /v1/responses)."},
    ro="Pentru endpoint-uri compatibile cu OpenAI (/v1/chat/completions și /v1/responses).",
    ru="Для OpenAI-совместимых эндпоинтов (/v1/chat/completions и /v1/responses).",
    th="สำหรับปลายทางที่เข้ากันได้กับ OpenAI (/v1/chat/completions และ /v1/responses)",
    tr="OpenAI uyumlu uç noktalar için (/v1/chat/completions ve /v1/responses).",
    zh="用于 OpenAI 兼容端点（/v1/chat/completions 和 /v1/responses）。",
    **{"zh-rTW": "用於 OpenAI 相容端點（/v1/chat/completions 和 /v1/responses）。"})

add("client_spoof_section_both",
    cs="Oba protokoly", de="Beide Protokolle", es="Ambos protocolos",
    fa="\u0647\u0631 \u062f\u0648 \u067e\u0631\u0648\u062a\u06a9\u0644",
    fil="Parehong protocol", fr="Les deux protocoles",
    hr="Oba protokola", hu="Mindkét protokoll", **{"in": "Kedua protokol"},
    it="Entrambi i protocolli", ja="両方のプロトコル", ko="두 프로토콜 모두",
    ms="Kedua-dua protokol", nl="Beide protocollen", pl="Oba protokoły",
    **{"pt-rBR": "Ambos os protocolos"}, ro="Ambele protocoale",
    ru="Оба протокола", th="ทั้งสองโปรโตคอล", tr="Her iki protokol",
    zh="双协议", **{"zh-rTW": "雙協定"})

add("client_spoof_both_footer",
    cs="Klienti, kteří umí protokol Anthropic i OpenAI.",
    de="Clients, die sowohl Anthropic- als auch OpenAI-Protokoll sprechen.",
    es="Clientes que hablan tanto el protocolo Anthropic como el de OpenAI.",
    fa="\u06a9\u0644\u0627\u06cc\u0646\u062a\u200c\u0647\u0627\u06cc\u06cc \u06a9\u0647 \u0647\u0631 \u062f\u0648 \u067e\u0631\u0648\u062a\u06a9\u0644 Anthropic \u0648 OpenAI \u0631\u0627 \u067e\u0634\u062a\u06cc\u0628\u0627\u0646\u06cc \u0645\u06cc\u200c\u06a9\u0646\u0646\u062f.",
    fil="Mga client na kayang magsalita ng parehong Anthropic at OpenAI protocol.",
    fr="Clients qui parlent à la fois le protocole Anthropic et OpenAI.",
    hr="Klijenti koji podržavaju i Anthropic i OpenAI protokol.",
    hu="Olyan kliensek, amelyek az Anthropic és az OpenAI protokollt is ismerik.",
    **{"in": "Klien yang mendukung protokol Anthropic maupun OpenAI."},
    it="Client che parlano sia il protocollo Anthropic sia quello OpenAI.",
    ja="Anthropic と OpenAI の両プロトコルに対応したクライアント。",
    ko="Anthropic과 OpenAI 프로토콜을 모두 지원하는 클라이언트.",
    ms="Klien yang menyokong protokol Anthropic dan OpenAI.",
    nl="Clients die zowel het Anthropic- als het OpenAI-protocol spreken.",
    pl="Klienci obsługujący zarówno protokół Anthropic, jak i OpenAI.",
    **{"pt-rBR": "Clientes que falam tanto o protocolo Anthropic quanto o OpenAI."},
    ro="Clienți care vorbesc atât protocolul Anthropic, cât și OpenAI.",
    ru="Клиенты, поддерживающие и протокол Anthropic, и OpenAI.",
    th="ไคลเอนต์ที่รองรับทั้งโปรโตคอล Anthropic และ OpenAI",
    tr="Hem Anthropic hem de OpenAI protokolünü konuşan istemciler.",
    zh="同时支持 Anthropic 和 OpenAI 两种协议的客户端。",
    **{"zh-rTW": "同時支援 Anthropic 和 OpenAI 兩種協定的用戶端。"})

# ── custom UA ─────────────────────────────────────────────────────
add("client_spoof_section_custom",
    cs="Vlastní", de="Benutzerdefiniert", es="Personalizado",
    fa="\u0633\u0641\u0627\u0631\u0634\u06cc", fil="Pasadya", fr="Personnalisé",
    hr="Prilagođeno", hu="Egyéni", **{"in": "Kustom"}, it="Personalizzato",
    ja="カスタム", ko="사용자 지정", ms="Tersuai", nl="Aangepast",
    pl="Niestandardowe", **{"pt-rBR": "Personalizado"}, ro="Personalizat",
    ru="Свой вариант", th="กำหนดเอง", tr="Özel",
    zh="自定义", **{"zh-rTW": "自訂"})

add("client_spoof_custom_name",
    cs="Vlastní User-Agent", de="Benutzerdefinierter User-Agent",
    es="User-Agent personalizado",
    fa="User-Agent \u0633\u0641\u0627\u0631\u0634\u06cc",
    fil="Custom na User-Agent", fr="User-Agent personnalisé",
    hr="Prilagođeni User-Agent", hu="Egyéni User-Agent",
    **{"in": "User-Agent kustom"}, it="User-Agent personalizzato",
    ja="カスタム User-Agent", ko="사용자 지정 User-Agent",
    ms="User-Agent tersuai", nl="Aangepaste User-Agent",
    pl="Niestandardowy User-Agent", **{"pt-rBR": "User-Agent personalizado"},
    ro="User-Agent personalizat", ru="Свой User-Agent",
    th="User-Agent ที่กำหนดเอง", tr="Özel User-Agent",
    zh="自定义 User-Agent", **{"zh-rTW": "自訂 User-Agent"})

add("client_spoof_custom_subtitle",
    cs="Zadejte přesný řetězec User-Agent, který potřebujete.",
    de="Geben Sie den exakten User-Agent-String ein, den Sie benötigen.",
    es="Escribe el User-Agent exacto que necesitas.",
    fa="\u0645\u062a\u0646 \u062f\u0642\u06cc\u0642 User-Agent \u0645\u0648\u0631\u062f \u0646\u06cc\u0627\u0632 \u062e\u0648\u062f \u0631\u0627 \u0648\u0627\u0631\u062f \u06a9\u0646\u06cc\u062f.",
    fil="I-type ang eksaktong User-Agent na kailangan mo.",
    fr="Saisissez la chaîne User-Agent exacte dont vous avez besoin.",
    hr="Unesite točan User-Agent koji vam je potreban.",
    hu="Adja meg a szükséges pontos User-Agent karakterláncot.",
    **{"in": "Masukkan User-Agent persis yang Anda butuhkan."},
    it="Inserisci lo User-Agent esatto che ti serve.",
    ja="必要な User-Agent 文字列を正確に入力してください。",
    ko="필요한 User-Agent 문자열을 정확히 입력하세요.",
    ms="Masukkan User-Agent tepat yang anda perlukan.",
    nl="Voer de exacte User-Agent in die je nodig hebt.",
    pl="Wprowadź dokładny ciąg User-Agent, którego potrzebujesz.",
    **{"pt-rBR": "Digite o User-Agent exato de que você precisa."},
    ro="Introduceți șirul User-Agent exact de care aveți nevoie.",
    ru="Введите точную строку User-Agent, которая вам нужна.",
    th="ป้อนสตริง User-Agent ที่ต้องการให้ตรงเป๊ะ",
    tr="İhtiyacınız olan User-Agent dizesini tam olarak girin.",
    zh="填你需要的那串精确 User-Agent。", **{"zh-rTW": "填你需要的那串精確 User-Agent。"})

add("client_spoof_custom_footer",
    cs="Nahrazuje se pouze User-Agent; žádné další identifikační hlavičky se nepřidávají.",
    de="Nur der User-Agent wird ersetzt; es werden keine weiteren Identitäts-Header hinzugefügt.",
    es="Solo se sustituye el User-Agent; no se añaden cabeceras de identidad adicionales.",
    fa="\u0641\u0642\u0637 User-Agent \u062c\u0627\u06cc\u06af\u0632\u06cc\u0646 \u0645\u06cc\u200c\u0634\u0648\u062f\u061b \u0647\u06cc\u0686 \u0647\u062f\u0631 \u0634\u0646\u0627\u0633\u0647\u0654 \u062f\u06cc\u06af\u0631\u06cc \u0627\u0636\u0627\u0641\u0647 \u0646\u0645\u06cc\u200c\u0634\u0648\u062f.",
    fil="Ang User-Agent lang ang pinapalitan; walang idinadagdag na karagdagang identity header.",
    fr="Seul l'User-Agent est remplacé ; aucun en-tête d'identité supplémentaire n'est ajouté.",
    hr="Zamjenjuje se samo User-Agent; dodatna identifikacijska zaglavlja se ne dodaju.",
    hu="Csak a User-Agent cserélődik le; további identitásfejlécek nem kerülnek hozzáadásra.",
    **{"in": "Hanya User-Agent yang diganti; tidak ada header identitas tambahan yang ditambahkan."},
    it="Viene sostituito solo lo User-Agent; non vengono aggiunte altre intestazioni di identità.",
    ja="置き換わるのは User-Agent のみで、追加の識別ヘッダーは付与されません。",
    ko="User-Agent만 교체되며 추가 식별 헤더는 붙지 않습니다.",
    ms="Hanya User-Agent yang diganti; tiada pengepala identiti tambahan ditambah.",
    nl="Alleen de User-Agent wordt vervangen; er worden geen extra identiteitsheaders toegevoegd.",
    pl="Podmieniany jest wyłącznie User-Agent; żadne dodatkowe nagłówki tożsamości nie są dodawane.",
    **{"pt-rBR": "Apenas o User-Agent é substituído; nenhum cabeçalho de identidade extra é adicionado."},
    ro="Se înlocuiește doar User-Agent-ul; nu se adaugă antete de identitate suplimentare.",
    ru="Заменяется только User-Agent; дополнительные идентифицирующие заголовки не добавляются.",
    th="แทนที่เฉพาะ User-Agent เท่านั้น ไม่มีการเพิ่มเฮดเดอร์ระบุตัวตนอื่น",
    tr="Yalnızca User-Agent değiştirilir; ek kimlik başlığı eklenmez.",
    zh="只替换 User-Agent，不加任何附加的身份标识头。", **{"zh-rTW": "只取代 User-Agent，不加任何附加的身分識別標頭。"})

add("client_spoof_custom_ua_label",
    cs="User-Agent", de="User-Agent", es="User-Agent", fa="User-Agent",
    fil="User-Agent", fr="User-Agent", hr="User-Agent", hu="User-Agent",
    **{"in": "User-Agent"}, it="User-Agent", ja="User-Agent", ko="User-Agent",
    ms="User-Agent", nl="User-Agent", pl="User-Agent",
    **{"pt-rBR": "User-Agent"}, ro="User-Agent", ru="User-Agent",
    th="User-Agent", tr="User-Agent", zh="User-Agent", **{"zh-rTW": "User-Agent"})

add("client_spoof_custom_ua_empty",
    cs="Prázdné — neprojeví se, dokud něco nezadáte.",
    de="Leer — wirkt erst, wenn Sie etwas eingeben.",
    es="Vacío: no tendrá efecto hasta que escribas algo.",
    fa="\u062e\u0627\u0644\u06cc \u2014 \u062a\u0627 \u0632\u0645\u0627\u0646\u06cc \u06a9\u0647 \u0686\u06cc\u0632\u06cc \u0648\u0627\u0631\u062f \u0646\u06a9\u0646\u06cc\u062f \u0627\u062b\u0631\u06cc \u0646\u062f\u0627\u0631\u062f.",
    fil="Walang laman — walang epekto hanggang may ilagay ka.",
    fr="Vide — sans effet tant que vous n'avez rien saisi.",
    hr="Prazno — nema učinka dok nešto ne unesete.",
    hu="Üres — nem lép életbe, amíg nem ír be valamit.",
    **{"in": "Kosong — tidak berlaku sampai Anda mengisinya."},
    it="Vuoto: non ha effetto finché non inserisci qualcosa.",
    ja="空 — 何か入力するまで反映されません。",
    ko="비어 있음 — 무엇인가 입력하기 전까지 적용되지 않습니다.",
    ms="Kosong — tidak berkesan sehingga anda mengisinya.",
    nl="Leeg — heeft geen effect tot je iets invult.",
    pl="Puste — nie działa, dopóki czegoś nie wpiszesz.",
    **{"pt-rBR": "Vazio — não tem efeito até você digitar algo."},
    ro="Gol — nu are efect până nu introduceți ceva.",
    ru="Пусто — не применяется, пока вы что-нибудь не введёте.",
    th="ว่าง — จะยังไม่มีผลจนกว่าจะกรอกอะไรลงไป",
    tr="Boş — bir şey girene kadar etkili olmaz.",
    zh="空 —— 填了才生效。", **{"zh-rTW": "空 —— 填了才生效。"})

add("client_spoof_custom_ua_save",
    cs="Uložit", de="Speichern", es="Guardar", fa="\u0630\u062e\u06cc\u0631\u0647",
    fil="I-save", fr="Enregistrer", hr="Spremi", hu="Mentés",
    **{"in": "Simpan"}, it="Salva", ja="保存", ko="저장", ms="Simpan",
    nl="Opslaan", pl="Zapisz", **{"pt-rBR": "Salvar"}, ro="Salvează",
    ru="Сохранить", th="บันทึก", tr="Kaydet", zh="保存", **{"zh-rTW": "儲存"})

add("client_spoof_custom_ua_save_hint",
    cs="Ukládá se odděleně od volby výše, takže přepínání profilů váš řetězec zachová.",
    de="Wird getrennt von der Auswahl oben gespeichert, sodass Ihr String beim Hin- und Herschalten zwischen Profilen erhalten bleibt.",
    es="Se guarda aparte de la selección de arriba, así que cambiar de perfil no borra tu cadena.",
    fa="\u062c\u062f\u0627 \u0627\u0632 \u0627\u0646\u062a\u062e\u0627\u0628 \u0628\u0627\u0644\u0627 \u0630\u062e\u06cc\u0631\u0647 \u0645\u06cc\u200c\u0634\u0648\u062f\u060c \u067e\u0633 \u0628\u0627 \u062c\u0627\u0628\u0647\u200c\u062c\u0627 \u06a9\u0631\u062f\u0646 \u067e\u0631\u0648\u0641\u0627\u06cc\u0644\u200c\u0647\u0627 \u0645\u062a\u0646 \u0634\u0645\u0627 \u062d\u0641\u0638 \u0645\u06cc\u200c\u0634\u0648\u062f.",
    fil="Hiwalay itong nase-save sa piniling nasa itaas, kaya hindi mawawala ang string mo kapag nagpalit-palit ka ng profile.",
    fr="Enregistré séparément de la sélection ci-dessus : changer de profil ne perd pas votre chaîne.",
    hr="Sprema se odvojeno od gornjeg odabira, pa prebacivanje profila ne gubi vaš niz.",
    hu="A fenti választástól külön tárolódik, így a profilok közti váltás nem veszíti el a karakterláncot.",
    **{"in": "Disimpan terpisah dari pilihan di atas, jadi berganti profil tidak menghilangkan string Anda."},
    it="Viene salvato separatamente dalla selezione qui sopra, quindi cambiare profilo non perde la tua stringa.",
    ja="上の選択とは別に保存されるため、プロファイルを切り替えても入力した文字列は失われません。",
    ko="위 선택과 별도로 저장되므로 프로필을 오가도 입력한 문자열이 유지됩니다.",
    ms="Disimpan berasingan daripada pilihan di atas, jadi menukar profil tidak menghilangkan string anda.",
    nl="Wordt apart van de selectie hierboven opgeslagen, dus wisselen van profiel verliest je string niet.",
    pl="Jest zapisywany osobno od wyboru powyżej, więc przełączanie profili nie gubi Twojego ciągu.",
    **{"pt-rBR": "É salvo separadamente da seleção acima, então trocar de perfil não perde sua string."},
    ro="Se salvează separat de selecția de mai sus, așa că schimbarea profilului nu pierde șirul introdus.",
    ru="Сохраняется отдельно от выбора выше, поэтому переключение профилей не теряет введённую строку.",
    th="บันทึกแยกจากการเลือกด้านบน ดังนั้นการสลับโปรไฟล์จะไม่ทำให้ข้อความที่กรอกหาย",
    tr="Yukarıdaki seçimden ayrı kaydedilir; profiller arasında geçiş yapmak dizenizi kaybetmez.",
    zh="跟上面的选择分开存，来回切档位不会把你填的串弄丢。",
    **{"zh-rTW": "跟上面的選擇分開存，來回切檔位不會把你填的字串弄丟。"})

# ── about ─────────────────────────────────────────────────────────
add("client_spoof_section_about",
    cs="Jak to funguje", de="So funktioniert es", es="Cómo funciona",
    fa="\u0686\u06af\u0648\u0646\u0647 \u06a9\u0627\u0631 \u0645\u06cc\u200c\u06a9\u0646\u062f",
    fil="Paano ito gumagana", fr="Comment ça marche",
    hr="Kako funkcionira", hu="Hogyan működik",
    **{"in": "Cara kerjanya"}, it="Come funziona", ja="仕組み",
    ko="작동 방식", ms="Cara ia berfungsi", nl="Hoe het werkt",
    pl="Jak to działa", **{"pt-rBR": "Como funciona"}, ro="Cum funcționează",
    ru="Как это работает", th="วิธีการทำงาน", tr="Nasıl çalışır",
    zh="工作原理", **{"zh-rTW": "運作原理"})

add("client_spoof_about_body",
    cs="Mění se pouze identifikační hlavičky: User-Agent a u některých klientů jejich podpisová hlavička (originator u Codexu, Copilot-Integration-Id u Copilota a podobně). Hlavičky, které určují význam požadavku — anthropic-version, anthropic-beta, content-type — se nikdy nemění, takže formát odpovědi zůstává ten, který Minis očekává.\n\nUser-Agent nastavený u konkrétního poskytovatele na jeho stránce detailu má vždy přednost před tímto globálním nastavením.\n\nPřihlašovací (OAuth) provoz se nikdy nemaškuje: tyto User-Agenty jsou svázány s přístupovým tokenem a jejich změna by token vydávala za ukradený.",
    de="Geändert werden nur Identitäts-Header: der User-Agent und bei manchen Clients deren Signatur-Header (originator bei Codex, Copilot-Integration-Id bei Copilot und so weiter). Header, die die Bedeutung der Anfrage bestimmen — anthropic-version, anthropic-beta, content-type — werden nie angefasst, damit das Antwortformat das bleibt, das Minis erwartet.\n\nEin im Detailbereich eines Anbieters gesetzter User-Agent hat immer Vorrang vor dieser globalen Einstellung.\n\nAnmeldeverkehr (OAuth) wird nie getarnt: Diese User-Agents sind an das Zugriffstoken gebunden, und eine Änderung ließe das Token gestohlen wirken.",
    es="Solo se cambian las cabeceras de identidad: el User-Agent y, en algunos clientes, su cabecera característica (originator en Codex, Copilot-Integration-Id en Copilot, etc.). Las cabeceras que determinan el significado de la petición — anthropic-version, anthropic-beta, content-type — nunca se tocan, así que el formato de respuesta sigue siendo el que Minis espera.\n\nUn User-Agent definido en la página de detalle de un proveedor siempre tiene prioridad sobre este ajuste global.\n\nEl tráfico de inicio de sesión (OAuth) nunca se disfraza: esos User-Agent están ligados al token de acceso y cambiarlos haría que el token pareciera robado.",
    fa="\u0641\u0642\u0637 \u0647\u062f\u0631\u0647\u0627\u06cc \u0634\u0646\u0627\u0633\u0647 \u062a\u063a\u06cc\u06cc\u0631 \u0645\u06cc\u200c\u06a9\u0646\u0646\u062f: User-Agent \u0648 \u062f\u0631 \u0628\u0631\u062e\u06cc \u06a9\u0644\u0627\u06cc\u0646\u062a\u200c\u0647\u0627 \u0647\u062f\u0631 \u0627\u0645\u0636\u0627\u06cc \u0622\u0646\u0647\u0627 (originator \u062f\u0631 Codex\u060c Copilot-Integration-Id \u062f\u0631 Copilot \u0648 \u0627\u0645\u0633\u0627\u0644 \u0622\u0646). \u0647\u062f\u0631\u0647\u0627\u06cc\u06cc \u06a9\u0647 \u0645\u0639\u0646\u0627\u06cc \u062f\u0631\u062e\u0648\u0627\u0633\u062a \u0631\u0627 \u062a\u0639\u06cc\u06cc\u0646 \u0645\u06cc\u200c\u06a9\u0646\u0646\u062f \u2014 anthropic-version\u060c anthropic-beta\u060c content-type \u2014 \u0647\u0631\u06af\u0632 \u062f\u0633\u062a \u062e\u0648\u0631\u062f\u0647 \u0646\u0645\u06cc\u200c\u0634\u0648\u0646\u062f\u060c \u0628\u0646\u0627\u0628\u0631\u0627\u06cc\u0646 \u0642\u0627\u0644\u0628 \u067e\u0627\u0633\u062e \u0647\u0645\u0627\u0646 \u0686\u06cc\u0632\u06cc \u0645\u06cc\u200c\u0645\u0627\u0646\u062f \u06a9\u0647 Minis \u0627\u0646\u062a\u0638\u0627\u0631 \u062f\u0627\u0631\u062f.\n\nUser-Agent\u06cc \u06a9\u0647 \u062f\u0631 \u0635\u0641\u062d\u0647\u0654 \u062c\u0632\u0626\u06cc\u0627\u062a \u06cc\u06a9 \u0632\u06cc\u0631\u0633\u0627\u062e\u062a \u062a\u0646\u0638\u06cc\u0645 \u0634\u062f\u0647 \u0647\u0645\u06cc\u0634\u0647 \u0628\u0631 \u0627\u06cc\u0646 \u062a\u0646\u0637\u06cc\u0645 \u0633\u0631\u0627\u0633\u0631\u06cc \u0627\u0648\u0644\u0648\u06cc\u062a \u062f\u0627\u0631\u062f.\n\n\u062a\u0631\u0627\u0641\u06cc\u06a9 \u0648\u0631\u0648\u062f (OAuth) \u0647\u0631\u06af\u0632 \u0627\u0633\u062a\u062a\u0627\u0631 \u0646\u0645\u06cc\u200c\u0634\u0648\u062f: \u0627\u06cc\u0646 User-Agent\u200c\u0647\u0627 \u0628\u0647 \u062a\u0648\u06a9\u0646 \u062f\u0633\u062a\u0631\u0633\u06cc \u0645\u0642\u06cc\u062f\u0646\u062f \u0648 \u062a\u063a\u06cc\u06cc\u0631\u0634\u0627\u0646 \u062a\u0648\u06a9\u0646 \u0631\u0627 \u062f\u0632\u062f\u06cc\u062f\u0647 \u0646\u0634\u0627\u0646 \u0645\u06cc\u200c\u062f\u0647\u062f.",
    fil="Mga identity header lang ang binabago: ang User-Agent at, sa ilang client, ang signature header nila (originator sa Codex, Copilot-Integration-Id sa Copilot, at iba pa). Ang mga header na nagtatakda ng kahulugan ng kahilingan — anthropic-version, anthropic-beta, content-type — ay hindi kailanman ginagalaw, kaya ang format ng tugon ay nananatiling inaasahan ng Minis.\n\nAng User-Agent na itinakda sa pahina ng detalye ng isang provider ay laging mas mataas kaysa sa pangkalahatang setting na ito.\n\nAng trapiko ng pag-sign in (OAuth) ay hindi kailanman pinagpapanggap: ang mga User-Agent na iyon ay nakatali sa access token, at ang pagbabago sa kanila ay gagawing mukhang ninakaw ang token.",
    fr="Seuls les en-têtes d'identité sont modifiés : l'User-Agent et, pour certains clients, leur en-tête de signature (originator pour Codex, Copilot-Integration-Id pour Copilot, etc.). Les en-têtes qui déterminent le sens de la requête — anthropic-version, anthropic-beta, content-type — ne sont jamais touchés, si bien que le format de réponse reste celui attendu par Minis.\n\nUn User-Agent défini dans la page de détail d'un fournisseur a toujours priorité sur ce réglage global.\n\nLe trafic de connexion (OAuth) n'est jamais déguisé : ces User-Agent sont liés au jeton d'accès et les modifier ferait passer le jeton pour volé.",
    hr="Mijenjaju se samo identifikacijska zaglavlja: User-Agent i, kod nekih klijenata, njihovo potpisno zaglavlje (originator kod Codexa, Copilot-Integration-Id kod Copilota i slično). Zaglavlja koja određuju značenje zahtjeva — anthropic-version, anthropic-beta, content-type — nikada se ne diraju, pa format odgovora ostaje onakav kakav Minis očekuje.\n\nUser-Agent postavljen na stranici pojedinosti pružatelja uvijek ima prednost pred ovom globalnom postavkom.\n\nPromet prijave (OAuth) nikada se ne prerušava: ti su User-Agenti vezani uz pristupni token i njihova bi promjena učinila da token izgleda ukraden.",
    hu="Csak az identitásfejlécek változnak: a User-Agent, és egyes klienseknél azok aláírásfejléce (originator a Codexnél, Copilot-Integration-Id a Copilotnál és így tovább). A kérés jelentését meghatározó fejlécek — anthropic-version, anthropic-beta, content-type — soha nem módosulnak, így a válasz formátuma az marad, amit a Minis vár.\n\nAz egyes szolgáltatók részletező oldalán beállított User-Agent mindig elsőbbséget élvez ezzel a globális beállítással szemben.\n\nA bejelentkezési (OAuth) forgalom soha nem álcázott: azok a User-Agentek a hozzáférési tokenhez kötődnek, és módosításuk ellopottnak tüntetné fel a tokent.",
    **{"in": "Hanya header identitas yang diubah: User-Agent dan, pada beberapa klien, header tanda tangannya (originator pada Codex, Copilot-Integration-Id pada Copilot, dan seterusnya). Header yang menentukan makna permintaan — anthropic-version, anthropic-beta, content-type — tidak pernah disentuh, sehingga format respons tetap seperti yang diharapkan Minis.\n\nUser-Agent yang diatur di halaman detail penyedia selalu menang atas pengaturan global ini.\n\nLalu lintas masuk (OAuth) tidak pernah disamarkan: User-Agent tersebut terikat pada access token, dan mengubahnya membuat token tampak dicuri."},
    it="Vengono modificati solo le intestazioni di identità: lo User-Agent e, per alcuni client, la loro intestazione di firma (originator per Codex, Copilot-Integration-Id per Copilot e così via). Le intestazioni che determinano il significato della richiesta — anthropic-version, anthropic-beta, content-type — non vengono mai toccate, così il formato della risposta resta quello atteso da Minis.\n\nUno User-Agent impostato nella pagina di dettaglio di un provider ha sempre la precedenza su questa impostazione globale.\n\nIl traffico di accesso (OAuth) non viene mai travestito: quegli User-Agent sono legati al token di accesso e modificarli farebbe sembrare il token rubato.",
    ja="変更されるのは識別ヘッダーだけです。User-Agent と、一部のクライアントではその署名ヘッダー（Codex の originator、Copilot の Copilot-Integration-Id など）です。リクエストの意味を決めるヘッダー — anthropic-version、anthropic-beta、content-type — には一切触れないため、レスポンスの形式は Minis が想定しているもののままです。\n\nプロバイダーの詳細画面で設定した User-Agent は、常にこのグローバル設定より優先されます。\n\nサインイン（OAuth）の通信は決して偽装されません。それらの User-Agent はアクセストークンに結び付いており、変更するとトークンが盗まれたように見えてしまうからです。",
    ko="변경되는 것은 식별 헤더뿐입니다. User-Agent와 일부 클라이언트의 서명 헤더(Codex의 originator, Copilot의 Copilot-Integration-Id 등)입니다. 요청의 의미를 결정하는 헤더 — anthropic-version, anthropic-beta, content-type — 는 절대 건드리지 않으므로 응답 형식은 Minis가 기대하는 그대로 유지됩니다.\n\n프로바이더 상세 화면에서 설정한 User-Agent는 항상 이 전역 설정보다 우선합니다.\n\n로그인(OAuth) 트래픽은 절대 위장하지 않습니다. 해당 User-Agent는 액세스 토큰에 묶여 있어 변경하면 토큰이 도난당한 것처럼 보이기 때문입니다.",
    ms="Hanya pengepala identiti yang diubah: User-Agent dan, bagi sesetengah klien, pengepala tandatangan mereka (originator pada Codex, Copilot-Integration-Id pada Copilot dan sebagainya). Pengepala yang menentukan makna permintaan — anthropic-version, anthropic-beta, content-type — tidak pernah disentuh, jadi format respons kekal seperti yang dijangka oleh Minis.\n\nUser-Agent yang ditetapkan pada halaman butiran penyedia sentiasa mengatasi tetapan global ini.\n\nTrafik log masuk (OAuth) tidak pernah disamarkan: User-Agent tersebut terikat pada token akses, dan mengubahnya akan membuatkan token kelihatan dicuri.",
    nl="Alleen identiteitsheaders worden gewijzigd: de User-Agent en bij sommige clients hun signatuurheader (originator bij Codex, Copilot-Integration-Id bij Copilot, enzovoort). Headers die de betekenis van het verzoek bepalen — anthropic-version, anthropic-beta, content-type — worden nooit aangeraakt, zodat het antwoordformaat blijft wat Minis verwacht.\n\nEen User-Agent die op de detailpagina van een provider is ingesteld, gaat altijd voor op deze globale instelling.\n\nInlogverkeer (OAuth) wordt nooit vermomd: die User-Agents zijn aan het toegangstoken gebonden en ze wijzigen zou het token gestolen laten lijken.",
    pl="Zmieniane są wyłącznie nagłówki tożsamości: User-Agent oraz, u niektórych klientów, ich nagłówek sygnatury (originator w Codexie, Copilot-Integration-Id w Copilocie itd.). Nagłówki decydujące o znaczeniu żądania — anthropic-version, anthropic-beta, content-type — nigdy nie są ruszane, więc format odpowiedzi pozostaje taki, jakiego oczekuje Minis.\n\nUser-Agent ustawiony na stronie szczegółów dostawcy zawsze ma pierwszeństwo przed tym ustawieniem globalnym.\n\nRuch logowania (OAuth) nigdy nie jest maskowany: te User-Agenty są powiązane z tokenem dostępu, a ich zmiana sprawiłaby, że token wyglądałby na skradziony.",
    **{"pt-rBR": "Apenas os cabeçalhos de identidade são alterados: o User-Agent e, em alguns clientes, seu cabeçalho de assinatura (originator no Codex, Copilot-Integration-Id no Copilot e assim por diante). Os cabeçalhos que determinam o significado da requisição — anthropic-version, anthropic-beta, content-type — nunca são tocados, então o formato da resposta continua sendo o que o Minis espera.\n\nUm User-Agent definido na página de detalhes de um provedor sempre tem prioridade sobre esta configuração global.\n\nO tráfego de login (OAuth) nunca é disfarçado: esses User-Agents estão vinculados ao token de acesso e alterá-los faria o token parecer roubado."},
    ro="Se modifică doar antetele de identitate: User-Agent-ul și, la unele clienți, antetul lor de semnătură (originator la Codex, Copilot-Integration-Id la Copilot și așa mai departe). Antetele care determină sensul cererii — anthropic-version, anthropic-beta, content-type — nu sunt niciodată atinse, astfel încât formatul răspunsului rămâne cel așteptat de Minis.\n\nUn User-Agent setat în pagina de detalii a unui furnizor are întotdeauna prioritate față de această setare globală.\n\nTraficul de autentificare (OAuth) nu este niciodată deghizat: acele User-Agent-uri sunt legate de tokenul de acces, iar modificarea lor ar face tokenul să pară furat.",
    ru="Меняются только идентифицирующие заголовки: User-Agent и, у некоторых клиентов, их сигнатурный заголовок (originator у Codex, Copilot-Integration-Id у Copilot и так далее). Заголовки, определяющие смысл запроса — anthropic-version, anthropic-beta, content-type — не трогаются никогда, поэтому формат ответа остаётся тем, которого ждёт Minis.\n\nUser-Agent, заданный на странице конкретного провайдера, всегда имеет приоритет над этой глобальной настройкой.\n\nТрафик входа (OAuth) никогда не маскируется: эти User-Agent привязаны к токену доступа, и их изменение заставило бы токен выглядеть украденным.",
    th="มีการเปลี่ยนแปลงเฉพาะเฮดเดอร์ระบุตัวตนเท่านั้น คือ User-Agent และสำหรับไคลเอนต์บางตัวก็คือเฮดเดอร์ลายเซ็นของมัน (originator ใน Codex, Copilot-Integration-Id ใน Copilot และอื่น ๆ) เฮดเดอร์ที่กำหนดความหมายของคำขอ — anthropic-version, anthropic-beta, content-type — จะไม่ถูกแตะต้องเลย รูปแบบการตอบกลับจึงยังเป็นแบบที่ Minis คาดไว้\n\nUser-Agent ที่ตั้งไว้ในหน้ารายละเอียดของผู้ให้บริการจะมีความสำคัญเหนือการตั้งค่าส่วนกลางนี้เสมอ\n\nทราฟฟิกการลงชื่อเข้าใช้ (OAuth) จะไม่ถูกปลอมตัวเลย: User-Agent เหล่านั้นผูกกับโทเค็นการเข้าถึง และการเปลี่ยนมันจะทำให้โทเค็นดูเหมือนถูกขโมย",
    tr="Yalnızca kimlik başlıkları değiştirilir: User-Agent ve bazı istemcilerde imza başlıkları (Codex'te originator, Copilot'ta Copilot-Integration-Id ve benzerleri). İsteğin anlamını belirleyen başlıklar — anthropic-version, anthropic-beta, content-type — asla değiştirilmez, böylece yanıt biçimi Minis'in beklediği biçimde kalır.\n\nBir sağlayıcının ayrıntı sayfasında ayarlanan User-Agent her zaman bu genel ayardan önce gelir.\n\nOturum açma (OAuth) trafiği asla gizlenmez: bu User-Agent'lar erişim belirtecine bağlıdır ve değiştirilmeleri belirteci çalınmış gibi gösterir.",
    zh="只改身份标识头：User-Agent，以及部分客户端的特征头（Codex 的 originator、Copilot 的 Copilot-Integration-Id 等）。决定请求语义的头 —— anthropic-version、anthropic-beta、content-type —— 一个都不动，所以响应格式还是 Minis 期望的那套。\n\n在某个 provider 详情页里单独设过 User-Agent 的，那个 provider 永远用你设的，全局伪装对它不生效。\n\n登录（OAuth）流量永不伪装：那些 User-Agent 跟 access token 绑定，改了会让 token 看起来是被盗的。",
    **{"zh-rTW": "只改身分識別標頭：User-Agent，以及部分用戶端的特徵標頭（Codex 的 originator、Copilot 的 Copilot-Integration-Id 等）。決定請求語意的標頭 —— anthropic-version、anthropic-beta、content-type —— 一個都不動，所以回應格式還是 Minis 期望的那套。\n\n在某個 provider 詳細頁裡單獨設過 User-Agent 的，那個 provider 永遠用你設的，全域偽裝對它不生效。\n\n登入（OAuth）流量永不偽裝：那些 User-Agent 跟 access token 綁定，改了會讓 token 看起來是被盜的。"})

add("client_spoof_unverified_hint",
    cs="Položky označené výstražnou ikonou mají User-Agent, který nešlo ověřit proti zdrojovému kódu. Jsou to nejlepší odhady — pokud vaše brána vyžaduje přesný řetězec, použijte Vlastní User-Agent.",
    de="Einträge mit Warnsymbol haben einen User-Agent, der nicht gegen den Quellcode verifiziert werden konnte. Es sind bestmögliche Näherungen — wenn Ihr Gateway eine exakte Zeichenfolge verlangt, nutzen Sie den benutzerdefinierten User-Agent.",
    es="Los elementos marcados con un signo de advertencia tienen un User-Agent que no pudo verificarse contra el código fuente. Son aproximaciones: si tu pasarela exige una cadena exacta, usa el User-Agent personalizado.",
    fa="\u0645\u0648\u0627\u0631\u062f\u06cc \u06a9\u0647 \u0639\u0644\u0627\u0645\u062a \u0647\u0634\u062f\u0627\u0631 \u062f\u0627\u0631\u0646\u062f User-Agent\u06cc \u062f\u0627\u0631\u0646\u062f \u06a9\u0647 \u0628\u0627 \u06a9\u062f \u0645\u0646\u0628\u0639 \u062a\u0623\u06cc\u06cc\u062f \u0646\u0634\u062f\u0647 \u0627\u0633\u062a. \u0627\u06cc\u0646\u200c\u0647\u0627 \u062a\u0642\u0631\u06cc\u0628\u06cc\u200c\u0627\u0646\u062f \u2014 \u0627\u06af\u0631 \u062f\u0631\u0648\u0627\u0632\u0647\u0654 \u0634\u0645\u0627 \u0645\u062a\u0646 \u062f\u0642\u06cc\u0642\u06cc \u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u062f\u060c \u0627\u0632 User-Agent \u0633\u0641\u0627\u0631\u0634\u06cc \u0627\u0633\u062a\u0641\u0627\u062f\u0647 \u06a9\u0646\u06cc\u062f.",
    fil="Ang mga item na may markang babala ay may User-Agent na hindi ma-verify laban sa source code. Mga pinakamalapit na hula lang ang mga ito — kung kailangan ng gateway mo ang eksaktong string, gamitin ang Custom na User-Agent.",
    fr="Les éléments marqués d'un avertissement ont un User-Agent qui n'a pas pu être vérifié dans le code source. Ce sont des approximations : si votre passerelle exige une chaîne exacte, utilisez l'User-Agent personnalisé.",
    hr="Stavke označene znakom upozorenja imaju User-Agent koji nije bilo moguće provjeriti prema izvornom kodu. To su najbolje procjene — ako vaš pristupnik zahtijeva točan niz, upotrijebite prilagođeni User-Agent.",
    hu="A figyelmeztető jellel jelölt elemek User-Agentje nem volt ellenőrizhető a forráskód alapján. Ezek a legjobb közelítések — ha az átjárója pontos karakterláncot követel, használja az egyéni User-Agentet.",
    **{"in": "Item yang ditandai tanda peringatan memiliki User-Agent yang tidak dapat diverifikasi terhadap kode sumber. Ini adalah perkiraan terbaik — jika gateway Anda menuntut string persis, gunakan User-Agent kustom."},
    it="Le voci contrassegnate da un avviso hanno uno User-Agent che non è stato possibile verificare nel codice sorgente. Sono approssimazioni: se il tuo gateway richiede una stringa esatta, usa lo User-Agent personalizzato.",
    ja="警告記号の付いた項目は、ソースコードで確認できなかった User-Agent です。あくまで推定値なので、ゲートウェイが正確な文字列を要求する場合はカスタム User-Agent をお使いください。",
    ko="경고 표시가 붙은 항목은 소스 코드로 검증하지 못한 User-Agent입니다. 최선의 추정치일 뿐이므로, 게이트웨이가 정확한 문자열을 요구한다면 사용자 지정 User-Agent를 사용하세요.",
    ms="Item yang ditandakan dengan tanda amaran mempunyai User-Agent yang tidak dapat disahkan terhadap kod sumber. Ini adalah anggaran terbaik — jika gateway anda memerlukan string tepat, gunakan User-Agent tersuai.",
    nl="Items met een waarschuwingssymbool hebben een User-Agent die niet tegen de broncode geverifieerd kon worden. Het zijn beste schattingen — als je gateway een exacte string eist, gebruik dan de aangepaste User-Agent.",
    pl="Pozycje oznaczone symbolem ostrzeżenia mają User-Agent, którego nie udało się zweryfikować w kodzie źródłowym. To najlepsze przybliżenia — jeśli Twoja brama wymaga dokładnego ciągu, użyj niestandardowego User-Agenta.",
    **{"pt-rBR": "Os itens marcados com um sinal de aviso têm um User-Agent que não pôde ser verificado no código-fonte. São as melhores aproximações — se o seu gateway exige uma string exata, use o User-Agent personalizado."},
    ro="Elementele marcate cu un semn de avertizare au un User-Agent care nu a putut fi verificat în codul sursă. Sunt cele mai bune aproximări — dacă gateway-ul dvs. cere un șir exact, folosiți User-Agent-ul personalizat.",
    ru="Пункты со значком предупреждения имеют User-Agent, который не удалось сверить с исходным кодом. Это наилучшие приближения — если ваш шлюз требует точную строку, используйте свой User-Agent.",
    th="รายการที่มีเครื่องหมายเตือนมี User-Agent ที่ตรวจสอบกับซอร์สโค้ดไม่ได้ เป็นเพียงการประมาณที่ดีที่สุด — หากเกตเวย์ของคุณต้องการสตริงที่ตรงเป๊ะ ให้ใช้ User-Agent ที่กำหนดเอง",
    tr="Uyarı işareti taşıyan öğelerin User-Agent'ı kaynak koda karşı doğrulanamadı. Bunlar en iyi tahminlerdir — ağ geçidiniz tam bir dize istiyorsa özel User-Agent'ı kullanın.",
    zh="带警告标记的档位，其 User-Agent 没能跟上游源码对上。这些只是尽力而为的前缀 —— 如果你的中转站要的是精确字符串，用「自定义 User-Agent」自己填。",
    **{"zh-rTW": "帶警告標記的檔位，其 User-Agent 沒能跟上游原始碼對上。這些只是盡力而為的前綴 —— 如果你的中轉站要的是精確字串，用「自訂 User-Agent」自己填。"})


LOCALES = ["cs", "de", "es", "fa", "fil", "fr", "hr", "hu", "in", "it",
           "ja", "ko", "ms", "nl", "pl", "pt-rBR", "ro", "ru", "th", "tr",
           "zh", "zh-rTW"]


def esc(s):
    """Escape for Android string resources.

    Three things aapt chokes on, in this order:
    - `&`, `<`, `>` are XML.
    - A bare apostrophe is a STRING-DELIMITER in Android resources, not a
      literal quote. `l'interruttore` fails with the misleading "Invalid
      unicode escape sequence in string" (aapt reads `\'` as an escape and
      then trips on the rest). The repo convention is to write `\\'`.
    - `\n` in a resource is a newline escape and must stay as the two-char
      sequence, which is what our source strings already contain.
    """
    out = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    out = out.replace("'", "\\'")
    # A real newline inside a <string> is flattened by aapt into whitespace,
    # collapsing the paragraph break. Android's escape is the two-character
    # sequence backslash-n, so convert real newlines to that.
    out = out.replace("\n", "\\n")
    return out


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else "."
    res = os.path.join(root, "src/android/app/src/main/res")
    total = 0
    for loc in LOCALES:
        path = os.path.join(res, "values-" + loc, "strings.xml")
        if not os.path.exists(path):
            print("!! missing locale dir:", loc)
            continue
        with open(path, encoding="utf-8") as f:
            content = f.read()

        # Idempotent: strip any previously-inserted block, then re-add.
        marker_start = "    <!-- [T-client-spoof] -->"
        if marker_start in content:
            start = content.index(marker_start)
            end = content.index("    <!-- [/T-client-spoof] -->") + len("    <!-- [/T-client-spoof] -->\n")
            content = content[:start] + content[end:]

        lines = [marker_start]
        for key in sorted(T):
            tr = T[key].get(loc)
            if tr is None:
                print(f"!! {loc}: no translation for {key}")
                continue
            lines.append(f'    <string name="{key}">{esc(tr)}</string>')
        lines.append("    <!-- [/T-client-spoof] -->")
        block = "\n".join(lines) + "\n"

        idx = content.rindex("</resources>")
        content = content[:idx] + block + content[idx:]

        with open(path, "w", encoding="utf-8") as f:
            f.write(content)
        total += 1
        print(f"ok {loc}: {len(T)} strings")

    print(f"\n{total} locale files updated")


if __name__ == "__main__":
    main()
