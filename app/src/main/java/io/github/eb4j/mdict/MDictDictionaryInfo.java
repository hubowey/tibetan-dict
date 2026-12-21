/*
 * MD4J, a parser library for MDict format.
 * Copyright (C) 2021 Hiroshi Miura.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.eb4j.mdict;


/**
 * XML data structure definition for MDict header.
 *
 * @author Hiroshi Miura
 */
public final class MDictDictionaryInfo {
        private String generatedByEngineVersion;

        private String requiredEngineVersion;

        private String format;

        private String keyCaseSensitive;

        private String stripKey;

        private String encrypted;

        private String registerBy;

        private String description;

        private String title;

        private String encoding;

        private String creationDate;

        private String compact;

        private String compat;

        private String left2Right;

        private String dataSourceFormat;

        private String styleSheet;

        private String regCode;

        private long keyBlockPosition;

    public String getGeneratedByEngineVersion() {
        return generatedByEngineVersion;
    }

    public void setGeneratedByEngineVersion(final String generatedByEngineVersion) {
        this.generatedByEngineVersion = generatedByEngineVersion;
    }

    public String getRequiredEngineVersion() {
        return requiredEngineVersion;
    }

    public void setRequiredEngineVersion(final String requiredEngineVersion) {
        this.requiredEngineVersion = requiredEngineVersion;
    }

    public String getFormat() {
        return format;
    }

    public void setFormat(final String format) {
        this.format = format;
    }

    public String getKeyCaseSensitive() {
        return keyCaseSensitive;
    }

    public void setKeyCaseSensitive(final String keyCaseSensitive) {
        this.keyCaseSensitive = keyCaseSensitive;
    }

    public String getStripKey() {
        return stripKey;
    }

    public void setStripKey(final String stripKey) {
        this.stripKey = stripKey;
    }

    public String getEncrypted() {
        return encrypted;
    }

    public void setEncrypted(final String encrypted) {
        this.encrypted = encrypted;
    }

    public String getRegisterBy() {
        return registerBy;
    }

    public void setRegisterBy(final String registerBy) {
        this.registerBy = registerBy;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(final String description) {
        this.description = description;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(final String title) {
        this.title = title;
    }

    public String getEncoding() {
        return encoding;
    }

    public void setEncoding(final String encoding) {
        this.encoding = encoding;
    }

    public String getCreationDate() {
        return creationDate;
    }

    public void setCreationDate(final String creationDate) {
        this.creationDate = creationDate;
    }

    public String getCompact() {
        return compact;
    }

    public void setCompact(final String compact) {
        this.compact = compact;
    }

    public String getCompat() {
        return compat;
    }

    public void setCompat(final String compat) {
        this.compat = compat;
    }

    public String getLeft2Right() {
        return left2Right;
    }

    public void setLeft2Right(final String left2Right) {
        this.left2Right = left2Right;
    }

    public String getDataSourceFormat() {
        return dataSourceFormat;
    }

    public void setDataSourceFormat(final String dataSourceFormat) {
        this.dataSourceFormat = dataSourceFormat;
    }

    public String getStyleSheet() {
        return styleSheet;
    }

    public void setStyleSheet(final String styleSheet) {
        this.styleSheet = styleSheet;
    }

    public String getRegCode() {
        return regCode;
    }

    public void setRegCode(final String regCode) {
        this.regCode = regCode;
    }

    public long getKeyBlockPosition() {
        return keyBlockPosition;
    }

    public void setKeyBlockPosition(final long keyBlockPosition) {
        this.keyBlockPosition = keyBlockPosition;
    }


    /**
     * Parse the MDX header attribute string without any XML library.
     * The header is a flat list of {@code Name="Value"} attributes, so a
     * small regex is sufficient and avoids jackson/StAX (unavailable on Android).
     */
    public static MDictDictionaryInfo parse(final String header) {
        MDictDictionaryInfo info = new MDictDictionaryInfo();
        java.util.regex.Matcher m = ATTR_PATTERN.matcher(header);
        while (m.find()) {
            String key = m.group(1);
            String value = unescapeXml(m.group(2));
            switch (key) {
                case "GeneratedByEngineVersion": info.generatedByEngineVersion = value; break;
                case "RequiredEngineVersion":    info.requiredEngineVersion = value; break;
                case "Format":                   info.format = value; break;
                case "KeyCaseSensitive":         info.keyCaseSensitive = value; break;
                case "StripKey":                 info.stripKey = value; break;
                case "Encrypted":                info.encrypted = value; break;
                case "RegisterBy":               info.registerBy = value; break;
                case "Description":              info.description = value; break;
                case "Title":                    info.title = value; break;
                case "Encoding":                 info.encoding = value; break;
                case "CreationDate":             info.creationDate = value; break;
                case "Compact":                  info.compact = value; break;
                case "Compat":                   info.compat = value; break;
                case "Left2Right":               info.left2Right = value; break;
                case "DataSourceFormat":         info.dataSourceFormat = value; break;
                case "StyleSheet":               info.styleSheet = value; break;
                case "RegCode":                  info.regCode = value; break;
                default: break;
            }
        }
        // Safe defaults: the parser calls startsWith("1.") and Integer.parseInt(Encrypted).
        if (info.requiredEngineVersion == null) info.requiredEngineVersion = "2.0";
        if (info.encrypted == null || info.encrypted.isEmpty()) info.encrypted = "0";
        return info;
    }

    private static final java.util.regex.Pattern ATTR_PATTERN =
            java.util.regex.Pattern.compile("([A-Za-z0-9]+)=\"([^\"]*)\"");

    /** Decode the handful of XML entities that may appear in header attributes. */
    private static String unescapeXml(final String s) {
        if (s == null || s.indexOf('&') < 0) return s;
        return s.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    @Override
    public String toString() {
        return "Dictionary{" + "generatedByEngineVersion='"
                + generatedByEngineVersion + '\'' + ", requiredEngineVersion='"
                + requiredEngineVersion + '\'' + ", format='"
                + format + '\'' + ", keyCaseSensitive='"
                + keyCaseSensitive + '\'' + ", stripKey='"
                + stripKey + '\'' + ", encrypted='"
                + encrypted + '\'' + ", registerBy='"
                + registerBy + '\'' + ", description='"
                + description + '\'' + ", title='"
                + title + '\'' + ", encoding='"
                + encoding + '\'' + ", creationDate='"
                + creationDate + '\'' + ", compact='"
                + compact + '\'' + ", compat='"
                + compat + '\'' + ", left2Right='"
                + left2Right + '\'' + ", dataSourceFormat='"
                + dataSourceFormat + '\'' + ", styleSheet='"
                + styleSheet + '\'' + '}';
    }
}
