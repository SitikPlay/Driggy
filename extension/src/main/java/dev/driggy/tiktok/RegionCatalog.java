/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Каталог регионов сгенерирован независимо по стандартам ISO 3166-1 alpha-2
 * и ITU-T E.212 на основе открытого MIT-датасета pbakondy/mcc-mnc-list
 * (Copyright (c) 2016 Peter Bakondy, MIT License; см. NOTICE.md).
 */
package dev.driggy.tiktok;

/**
 * Built-in catalog of 230 regions (ISO 3166-1 alpha-2, MCC+MNC, carrier name)
 * compiled from open ITU-T E.212 / ISO 3166-1 data.
 */
public final class RegionCatalog {

    public static final class RegionEntry {
        public final String iso;
        public final String mccmnc;
        public final String carrier;
        public final String displayName;

        public RegionEntry(String iso, String mccmnc, String carrier, String displayName) {
            this.iso = iso;
            this.mccmnc = mccmnc;
            this.carrier = carrier;
            this.displayName = displayName;
        }
    }

    public static final String DEFAULT_ISO = "nl";

    public static final RegionEntry[] ENTRIES = {
        new RegionEntry("nl", "20416", "T-Mobile", "Netherlands"),
        new RegionEntry("us", "310410", "AT&T", "United States"),
        new RegionEntry("gb", "23415", "Vodafone UK", "United Kingdom"),
        new RegionEntry("de", "26201", "Telekom", "Germany"),
        new RegionEntry("fr", "20801", "Orange", "France"),
        new RegionEntry("es", "21407", "Movistar", "Spain"),
        new RegionEntry("it", "22288", "WINDTRE", "Italy"),
        new RegionEntry("se", "24001", "Telia", "Sweden"),
        new RegionEntry("pl", "26001", "Plus", "Poland"),
        new RegionEntry("ua", "25503", "Kyivstar", "Ukraine"),
        new RegionEntry("kz", "40101", "Beeline", "Kazakhstan"),
        new RegionEntry("ru", "25001", "MTS", "Russia"),
        new RegionEntry("by", "25706", "beCloud", "Belarus"),
        new RegionEntry("tr", "28602", "Vodafone", "Turkey"),
        new RegionEntry("jp", "44020", "SoftBank", "Japan"),
        new RegionEntry("kr", "45005", "SKTelecom", "South Korea"),
        new RegionEntry("in", "40422", "Vi India", "India"),
        new RegionEntry("cn", "46001", "China Unicom", "China"),
        new RegionEntry("br", "72402", "TIM", "Brazil"),
        new RegionEntry("mx", "334050", "AT&T", "Mexico"),
        new RegionEntry("ca", "302720", "Rogers Wireless", "Canada"),
        new RegionEntry("au", "50502", "Optus", "Australia"),
        new RegionEntry("af", "41201", "AWCC", "Afghanistan"),
        new RegionEntry("al", "27601", "ONE", "Albania"),
        new RegionEntry("dz", "60301", "Mobilis", "Algeria"),
        new RegionEntry("as", "54411", "Bluesky", "American Samoa"),
        new RegionEntry("ad", "21303", "Som", "Andorra"),
        new RegionEntry("ao", "63102", "UNITEL", "Angola"),
        new RegionEntry("ai", "365010", "Digicel", "Anguilla"),
        new RegionEntry("ag", "344920", "FLOW", "Antigua and Barbuda"),
        new RegionEntry("ar", "722341", "Personal", "Argentina"),
        new RegionEntry("am", "28310", "Ucom", "Armenia"),
        new RegionEntry("aw", "36301", "SETAR", "Aruba"),
        new RegionEntry("at", "23203", "Magenta", "Austria"),
        new RegionEntry("az", "40002", "Bakcell", "Azerbaijan"),
        new RegionEntry("bs", "36439", "BTC", "Bahamas"),
        new RegionEntry("bh", "42604", "stc", "Bahrain"),
        new RegionEntry("bd", "47003", "Banglalink", "Bangladesh"),
        new RegionEntry("bb", "342750", "Digicel", "Barbados"),
        new RegionEntry("be", "20601", "Proximus", "Belgium"),
        new RegionEntry("bz", "70267", "DigiCell", "Belize"),
        new RegionEntry("bj", "61603", "MTN", "Benin"),
        new RegionEntry("bm", "338050", "Digicel Bermuda", "Bermuda"),
        new RegionEntry("bt", "40211", "B-Mobile", "Bhutan"),
        new RegionEntry("bo", "73603", "Tigo", "Bolivia"),
        new RegionEntry("ba", "21803", "HT-ERONET", "Bosnia and Herzegovina"),
        new RegionEntry("bw", "65202", "Orange", "Botswana"),
        new RegionEntry("vg", "348770", "Digicel", "British Virgin Islands"),
        new RegionEntry("bn", "52811", "DST", "Brunei"),
        new RegionEntry("bg", "28403", "Vivacom", "Bulgaria"),
        new RegionEntry("bf", "61301", "Telmob", "Burkina Faso"),
        new RegionEntry("bi", "64208", "Lumitel", "Burundi"),
        new RegionEntry("kh", "45602", "Smart", "Cambodia"),
        new RegionEntry("cm", "62401", "MTN Cameroon", "Cameroon"),
        new RegionEntry("cv", "62501", "CVMOVEL", "Cape Verde"),
        new RegionEntry("ky", "346140", "FLOW", "Cayman Islands"),
        new RegionEntry("cf", "62303", "Orange", "Central African Republic"),
        new RegionEntry("td", "62201", "Airtel", "Chad"),
        new RegionEntry("cl", "73002", "Movistar", "Chile"),
        new RegionEntry("co", "732123", "Movistar", "Colombia"),
        new RegionEntry("km", "65402", "TELCO SA", "Comoros"),
        new RegionEntry("cg", "62901", "Airtel", "Congo"),
        new RegionEntry("ck", "54801", "Vodafone", "Cook Islands"),
        new RegionEntry("cr", "71204", "Liberty", "Costa Rica"),
        new RegionEntry("ci", "61202", "Moov", "Cote d'Ivoire"),
        new RegionEntry("hr", "21901", "HT HR", "Croatia"),
        new RegionEntry("cu", "36801", "CUBACEL", "Cuba"),
        new RegionEntry("cy", "28001", "Cytamobile-Vodafone", "Cyprus"),
        new RegionEntry("cz", "23003", "Vodafone", "Czech Republic"),
        new RegionEntry("dk", "23806", "3", "Denmark"),
        new RegionEntry("dj", "63801", "Evatis", "Djibouti"),
        new RegionEntry("dm", "366020", "Digicel", "Dominica"),
        new RegionEntry("do", "37001", "Altice", "Dominican Republic"),
        new RegionEntry("cd", "63001", "Vodacom", "DR Congo"),
        new RegionEntry("tl", "51403", "Telemor", "East Timor"),
        new RegionEntry("ec", "74001", "Claro", "Ecuador"),
        new RegionEntry("eg", "60201", "Orange", "Egypt"),
        new RegionEntry("sv", "70604", "Movistar", "El Salvador"),
        new RegionEntry("gq", "62703", "Muni", "Equatorial Guinea"),
        new RegionEntry("er", "65701", "Eritel", "Eritrea"),
        new RegionEntry("ee", "24802", "Elisa", "Estonia"),
        new RegionEntry("sz", "65310", "MTN Eswatini", "Eswatini"),
        new RegionEntry("et", "63601", "MTN", "Ethiopia"),
        new RegionEntry("fk", "750001", "Sure", "Falkland Islands"),
        new RegionEntry("fo", "28801", "Føroya Tele", "Faroe Islands"),
        new RegionEntry("fm", "55001", "FSMTC", "Federated States of Micronesia"),
        new RegionEntry("fj", "54202", "Digicel", "Fiji"),
        new RegionEntry("fi", "24405", "Elisa", "Finland"),
        new RegionEntry("bq", "36291", "FLOW", "Former Netherlands Antilles"),
        new RegionEntry("bl", "34001", "Orange", "French Antilles"),
        new RegionEntry("yt", "64702", "Only", "French Departments and Territories in the Indian Ocean"),
        new RegionEntry("gf", "34001", "Orange", "French Guiana"),
        new RegionEntry("pf", "54715", "Vodafone", "French Polynesia"),
        new RegionEntry("ga", "62801", "Libertis", "Gabon"),
        new RegionEntry("gm", "60702", "Africell", "Gambia"),
        new RegionEntry("ge", "28202", "Magti", "Georgia"),
        new RegionEntry("gh", "62001", "MTN", "Ghana"),
        new RegionEntry("gi", "26601", "GibTel", "Gibraltar"),
        new RegionEntry("gr", "20205", "Vodafone", "Greece"),
        new RegionEntry("gl", "29001", "tusass", "Greenland"),
        new RegionEntry("gd", "352030", "Digicel", "Grenada"),
        new RegionEntry("gu", "310140", "GTA Wireless", "Guam"),
        new RegionEntry("gt", "70401", "Claro", "Guatemala"),
        new RegionEntry("gg", "23455", "Sure Mobile", "Guernsey"),
        new RegionEntry("gn", "61101", "Orange", "Guinea"),
        new RegionEntry("gw", "63203", "Orange", "Guinea-Bissau"),
        new RegionEntry("gy", "73801", "Digicel", "Guyana"),
        new RegionEntry("ht", "37203", "Natcom", "Haiti"),
        new RegionEntry("hn", "708002", "Tigo", "Honduras"),
        new RegionEntry("hk", "45412", "CMCC HK", "Hong Kong"),
        new RegionEntry("hu", "21630", "Telekom", "Hungary"),
        new RegionEntry("is", "27401", "Síminn", "Iceland"),
        new RegionEntry("id", "51010", "Telkomsel", "Indonesia"),
        new RegionEntry("ir", "43235", "MTN Irancell", "Iran"),
        new RegionEntry("iq", "41820", "Zain", "Iraq"),
        new RegionEntry("ie", "27203", "Eir", "Ireland"),
        new RegionEntry("im", "23436", "Sure Mobile", "Isle of Man"),
        new RegionEntry("il", "42501", "Partner", "Israel"),
        new RegionEntry("jm", "338180", "FLOW", "Jamaica"),
        new RegionEntry("je", "23450", "JT", "Jersey"),
        new RegionEntry("jo", "41677", "Orange", "Jordan"),
        new RegionEntry("ke", "63902", "Safaricom", "Kenya"),
        new RegionEntry("ki", "54501", "Kiribati - ATH", "Kiribati"),
        new RegionEntry("xk", "22101", "Vala", "Kosovo"),
        new RegionEntry("kw", "41903", "Ooredoo", "Kuwait"),
        new RegionEntry("kg", "43705", "MegaCom", "Kyrgyzstan"),
        new RegionEntry("la", "45701", "LaoTel", "Laos"),
        new RegionEntry("lv", "24701", "LMT", "Latvia"),
        new RegionEntry("lb", "41501", "Alfa", "Lebanon"),
        new RegionEntry("ls", "65101", "Vodacom", "Lesotho"),
        new RegionEntry("lr", "61807", "Orange LBR", "Liberia"),
        new RegionEntry("ly", "60601", "Madar", "Libya"),
        new RegionEntry("li", "29501", "Swisscom", "Liechtenstein"),
        new RegionEntry("lt", "24603", "Tele2", "Lithuania"),
        new RegionEntry("lu", "27077", "Tango", "Luxembourg"),
        new RegionEntry("mo", "45505", "3", "Macau"),
        new RegionEntry("mg", "64601", "Airtel", "Madagascar"),
        new RegionEntry("mw", "65001", "TNM", "Malawi"),
        new RegionEntry("my", "502153", "unifi", "Malaysia"),
        new RegionEntry("mv", "47201", "Dhiraagu", "Maldives"),
        new RegionEntry("ml", "61001", "Malitel", "Mali"),
        new RegionEntry("mt", "27877", "Melita", "Malta"),
        new RegionEntry("mh", "55101", "Marshall Islands National Telecommunications Authority", "Marshall Islands"),
        new RegionEntry("mr", "60902", "Chinguitel", "Mauritania"),
        new RegionEntry("mu", "61701", "my.t", "Mauritius"),
        new RegionEntry("md", "25901", "Orange", "Moldova"),
        new RegionEntry("mc", "21210", "Office des Telephones", "Monaco"),
        new RegionEntry("mn", "42888", "Unitel", "Mongolia"),
        new RegionEntry("me", "29702", "telekom.me", "Montenegro"),
        new RegionEntry("ms", "33805", "Digicel", "Montserrat"),
        new RegionEntry("ma", "60405", "INWI", "Morocco"),
        new RegionEntry("mz", "64304", "Vodacom", "Mozambique"),
        new RegionEntry("mm", "41409", "Mytel", "Myanmar"),
        new RegionEntry("na", "64903", "TN Mobile", "Namibia"),
        new RegionEntry("nr", "53602", "Digicel", "Nauru"),
        new RegionEntry("np", "42904", "SmartCell", "Nepal"),
        new RegionEntry("nc", "54601", "Mobilis", "New Caledonia"),
        new RegionEntry("nz", "53005", "Spark", "New Zealand"),
        new RegionEntry("ni", "710300", "Tigo", "Nicaragua"),
        new RegionEntry("ne", "61402", "Airtel", "Niger"),
        new RegionEntry("ng", "62130", "MTN", "Nigeria"),
        new RegionEntry("nu", "55501", "Telecom Niue", "Niue"),
        new RegionEntry("nf", "50510", "Norfolk Telecom", "Norfolk Island"),
        new RegionEntry("kp", "46705", "Koryolink", "North Korea"),
        new RegionEntry("mk", "29403", "A1 MK", "North Macedonia"),
        new RegionEntry("mp", "310110", "IT&E Wireless", "Northern Mariana Islands"),
        new RegionEntry("no", "24202", "Telia", "Norway"),
        new RegionEntry("om", "42203", "Ooredoo", "Oman"),
        new RegionEntry("pk", "41001", "Jazz", "Pakistan"),
        new RegionEntry("pw", "55201", "PNCC", "Palau"),
        new RegionEntry("ps", "42506", "Ooredoo", "Palestine"),
        new RegionEntry("pa", "71402", "Tigo", "Panama"),
        new RegionEntry("pg", "53703", "Digicel", "Papua New Guinea"),
        new RegionEntry("py", "74405", "Personal", "Paraguay"),
        new RegionEntry("pe", "71606", "Movistar", "Peru"),
        new RegionEntry("ph", "51503", "SMART", "Philippines"),
        new RegionEntry("pt", "26806", "MEO", "Portugal"),
        new RegionEntry("pr", "310260", "T-Mobile", "Puerto Rico"),
        new RegionEntry("qa", "42701", "Ooredoo", "Qatar"),
        new RegionEntry("ro", "22601", "Vodafone", "Romania"),
        new RegionEntry("rw", "63517", "Olleh", "Rwanda"),
        new RegionEntry("sh", "65801", "Sure", "Saint Helena, Ascension and Tristan da Cunha"),
        new RegionEntry("kn", "356050", "Digicel", "Saint Kitts and Nevis"),
        new RegionEntry("lc", "33805", "Digicel", "Saint Lucia"),
        new RegionEntry("pm", "30802", "GLOBALTEL", "Saint Pierre and Miquelon"),
        new RegionEntry("vc", "360050", "Digicel", "Saint Vincent and the Grenadines"),
        new RegionEntry("ws", "54901", "Digicel", "Samoa"),
        new RegionEntry("sm", "29201", "PRIMA", "San Marino"),
        new RegionEntry("sa", "42004", "Zain SA", "Saudi Arabia"),
        new RegionEntry("sn", "60802", "Free", "Senegal"),
        new RegionEntry("rs", "22001", "Yettel", "Serbia"),
        new RegionEntry("sc", "63310", "Airtel", "Seychelles"),
        new RegionEntry("sl", "61901", "Orange", "Sierra Leone"),
        new RegionEntry("sg", "52505", "StarHub", "Singapore"),
        new RegionEntry("sk", "23102", "Telekom", "Slovakia"),
        new RegionEntry("si", "29340", "A1 SI", "Slovenia"),
        new RegionEntry("sb", "54001", "BREEZE", "Solomon Islands"),
        new RegionEntry("so", "63720", "SOMNET", "Somalia"),
        new RegionEntry("za", "65510", "MTN", "South Africa"),
        new RegionEntry("ss", "65906", "Zain", "South Sudan"),
        new RegionEntry("lk", "41301", "SLTMobitel", "Sri Lanka"),
        new RegionEntry("sd", "63407", "Sudani One", "Sudan"),
        new RegionEntry("sr", "74602", "Telesur", "Suriname"),
        new RegionEntry("ch", "22801", "Swisscom", "Switzerland"),
        new RegionEntry("sy", "41701", "Syriatel", "Syria"),
        new RegionEntry("st", "62601", "CSTmovel", "São Tomé and Príncipe"),
        new RegionEntry("tw", "46601", "FarEasTone", "Taiwan"),
        new RegionEntry("tj", "43604", "Babilon-M", "Tajikistan"),
        new RegionEntry("tz", "64002", "tiGO", "Tanzania"),
        new RegionEntry("th", "52003", "AIS", "Thailand"),
        new RegionEntry("tg", "61501", "Togo Cell", "Togo"),
        new RegionEntry("tk", "55401", "Teletok", "Tokelau"),
        new RegionEntry("to", "53988", "Digicel", "Tonga"),
        new RegionEntry("tt", "37412", "bmobile", "Trinidad and Tobago"),
        new RegionEntry("tn", "60503", "Ooredoo", "Tunisia"),
        new RegionEntry("tm", "43802", "TM-Cell", "Turkmenistan"),
        new RegionEntry("tc", "338050", "Digicel", "Turks and Caicos Islands"),
        new RegionEntry("tv", "55301", "TTC", "Tuvalu"),
        new RegionEntry("ug", "64110", "MTN", "Uganda"),
        new RegionEntry("ae", "42403", "du", "United Arab Emirates"),
        new RegionEntry("vi", "310260", "T-Mobile", "United States Virgin Islands"),
        new RegionEntry("uy", "74801", "Antel", "Uruguay"),
        new RegionEntry("uz", "43405", "Ucell", "Uzbekistan"),
        new RegionEntry("vu", "54105", "Digicel", "Vanuatu"),
        new RegionEntry("ve", "73404", "Movistar", "Venezuela"),
        new RegionEntry("vn", "45202", "Vinaphone", "Vietnam"),
        new RegionEntry("wf", "54301", "Manuia", "Wallis and Futuna"),
        new RegionEntry("ye", "42102", "YOU", "Yemen"),
        new RegionEntry("zm", "64501", "Airtel", "Zambia"),
        new RegionEntry("zw", "64804", "Econet", "Zimbabwe"),
    };

    private RegionCatalog() {}

    public static boolean isValidIso(String iso) {
        if (iso == null) return false;
        String normalized = iso.trim().toLowerCase(java.util.Locale.ROOT);
        if (normalized.isEmpty()) return false;
        for (RegionEntry entry : ENTRIES) {
            if (entry.iso.equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    public static RegionEntry findByIso(String iso) {
        if (iso != null) {
            String normalized = iso.trim().toLowerCase(java.util.Locale.ROOT);
            for (RegionEntry entry : ENTRIES) {
                if (entry.iso.equals(normalized)) {
                    return entry;
                }
            }
        }
        for (RegionEntry entry : ENTRIES) {
            if (entry.iso.equals(DEFAULT_ISO)) {
                return entry;
            }
        }
        return ENTRIES[0];
    }

    public static String flagEmoji(String iso) {
        if (iso == null) return "";
        String clean = iso.trim().toUpperCase(java.util.Locale.ROOT);
        if (clean.length() != 2) return "";
        char c1 = clean.charAt(0);
        char c2 = clean.charAt(1);
        if (c1 < 'A' || c1 > 'Z' || c2 < 'A' || c2 > 'Z') return "";
        int first = 0x1F1E6 + (c1 - 'A');
        int second = 0x1F1E6 + (c2 - 'A');
        return new String(Character.toChars(first)) + new String(Character.toChars(second));
    }

    public static String buildCheatSheet() {
        StringBuilder out = new StringBuilder();
        out.append("# Driggy Region Codes (ISO -> MCC+MNC | Carrier | Country)\n\n");
        for (RegionEntry e : ENTRIES) {
            out.append(e.iso).append(" = ").append(e.mccmnc)
               .append(" | ").append(e.carrier)
               .append(" | ").append(e.displayName).append('\n');
        }
        return out.toString();
    }
}
