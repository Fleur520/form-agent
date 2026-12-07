package com.formagent.api;
import java.text.Normalizer;
import java.util.regex.Pattern;
final class MedicalInputScreen {
    private static final Pattern P=Pattern.compile("(?im)(?:身份证(?:号)?|患者姓名|姓名|手机号|联系电话|住址|家庭地址|病案号|住院号|门诊号)\\s*[:：]\\s*\\S+|\\b\\d{17}[\\dXx]\\b|(?<!\\d)1[3-9]\\d{9}(?!\\d)|[\\w.+-]+@[\\w.-]+\\.[A-Za-z]{2,}|^\\s*(?:patient name|full name|phone|address|national id|medical record number)\\s*:\\s*\\S+");
    static boolean hasIdentifiers(String text){return P.matcher(Normalizer.normalize(text,Normalizer.Form.NFKC)).find();}
}
