package com.meteorite.unsuspiciousblock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 模组常量 */
public class Constants {
    public static final String MOD_ID = "unsuspiciousblock";
    // 初始化日志统一前缀——日志格式在整合包/崩溃报告中会被裁掉 logger 名，消息自带模组 ID 才可溯源
    public static final String LOG_TAG = "[" + MOD_ID + "] ";
    public static final Logger LOG = LoggerFactory.getLogger(MOD_ID);
    /** 开发启动可将目录传输和战利品求值诊断写入常规日志。 */
    public static final boolean LOOT_PROFILE_ENABLED = Boolean.getBoolean("usb.loot.profile");
    /** 开发或排障期间将战利品运行期解析、追踪与同步链路日志写入常规日志。 */
    public static final boolean LOOT_TRACE_ENABLED = Boolean.parseBoolean(
            System.getProperty("usb.loot.trace", System.getenv("USB_LOOT_TRACE")));
}
