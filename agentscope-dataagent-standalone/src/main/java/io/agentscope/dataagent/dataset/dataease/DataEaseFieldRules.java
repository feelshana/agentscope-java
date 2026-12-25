package io.agentscope.dataagent.dataset.dataease;

import java.util.regex.Pattern;

/**
 * What a field name tells about how it may be counted. DataEase only knows types, so a phone
 * number is as summable as an amount; these rules are the platform's own guard and the basis of
 * outlines made without the model.
 */
final class DataEaseFieldRules {
    private static final Pattern ID =
            Pattern.compile("(?i)(^|[^a-z])id$|编号|主键|编码|uuid|手机|电话|身份证|工号|phone|(url|链接)$");
    private static final Pattern CAMEL_ID = Pattern.compile("[a-z]I[dD]$");
    private static final Pattern PERSON =
            Pattern.compile(
                    "(?i)姓名|账号|用户名|手机|电话|邮箱|负责人|操作人|创建人|更新人|修改人|审批人|联系人|身份证|工号"
                            + "|user_?name|account|phone|e?mail|duty_person|operator|creator");
    private static final Pattern RATIO =
            Pattern.compile("(?i)率$|率[（(]|比例|占比|百分比|单价|均价|平均|rate$|ratio|percent|avg|price");
    private static final Pattern ADDITIVE =
            Pattern.compile(
                    "(?i)[数量额]$|次数|人数|金额|收入|支出|费用|成本|利润|时长|合计|总计"
                        + "|storage|amount|count|total|qty|quantity|revenue|cost|sales|duration");
    private static final Pattern LOADED =
            Pattern.compile("(?i)入库|更新|修改|同步|加载|抽取|updat|modif|load|etl|sync|insert");
    private static final Pattern CREATED = Pattern.compile("(?i)创建|新建|注册|建立|开通|creat|regist");
    private static final Pattern EVENTS =
            Pattern.compile("(?i)日志|流水|订单|交易|支付|问答|访问|点击|浏览|调用|操作|行为|事件|log|event|order|trade");
    private static final Pattern WEEKDAY = Pattern.compile("(?i)week_?day|星期");
    private static final Pattern DATE_NAME =
            Pattern.compile("(?i)日期|时间|账期|月份|年月|date|time|(^|_)day$|month");
    private static final Pattern DATE_TEXT =
            Pattern.compile(
                    "(19|20)\\d{2}([-/.年]?(0?[1-9]|1[0-2]))([-/.月]?(0?[1-9]|[12]\\d|3[01])日?)?.*");

    private DataEaseFieldRules() {}

    /** What a date field records, best first: the choice when a dataset has several. */
    enum DateRole {
        BUSINESS,
        CREATED,
        LOADED
    }

    /** A number or text that only identifies something: adding it up means nothing. */
    static boolean identifier(String name) {
        return ID.matcher(plain(name)).find() || CAMEL_ID.matcher(plain(name)).find();
    }

    /** A field about people: the assistant may know how many, never who. */
    static boolean person(String name) {
        return PERSON.matcher(name).find();
    }

    /** A rate or unit price: averaged, not summed. */
    static boolean ratio(String name) {
        return RATIO.matcher(plain(name)).find();
    }

    /** A numeric field that is plainly an amount; codes and flags are numeric too. */
    static boolean additive(String name) {
        return !identifier(name) && !ratio(name) && ADDITIVE.matcher(plain(name)).find();
    }

    static boolean weekday(String name) {
        return WEEKDAY.matcher(name).find();
    }

    static DateRole dateRole(String field) {
        if (LOADED.matcher(field).find()) return DateRole.LOADED;
        return CREATED.matcher(field).find() ? DateRole.CREATED : DateRole.BUSINESS;
    }

    /** Whether each row of the dataset is something that happened, judging by its name. */
    static boolean events(String datasetName) {
        return datasetName != null && EVENTS.matcher(datasetName).find();
    }

    /** A text field that holds dates and therefore cannot carry the date filter. */
    static boolean dateText(String field, String example) {
        return DATE_NAME.matcher(field).find()
                && example != null
                && DATE_TEXT.matcher(example.trim()).matches();
    }

    /** The name people use: "报表id_数量" → "报表", "操作人_copy" → "操作人", "记录数*" → "记录数". */
    static String plain(String name) {
        return name == null ? "" : name.trim().replaceAll("\\*$|(_copy|_数量)$", "").trim();
    }

    /** What a category field groups by: "模块名称" → "模块". */
    static String subject(String name) {
        String s = plain(name).replaceAll("(?i)(名称|名|_?id|编号)$", "").trim();
        return s.isEmpty() ? plain(name) : s;
    }
}
