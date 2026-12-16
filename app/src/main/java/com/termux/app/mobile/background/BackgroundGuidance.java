package com.termux.app.mobile.background;
import java.util.Locale;
public final class BackgroundGuidance {
    private BackgroundGuidance() { }
    public static String family(String manufacturer,String brand) {
        String s=(manufacturer+" "+brand).toLowerCase(Locale.ROOT);
        if(s.contains("honor"))return "HONOR";
        if(s.contains("huawei"))return "HUAWEI";
        if(s.contains("xiaomi")||s.contains("redmi")||s.contains("poco"))return "XIAOMI";
        if(s.contains("oppo")||s.contains("oneplus")||s.contains("realme"))return "OPPO";
        if(s.contains("vivo")||s.contains("iqoo"))return "VIVO";
        if(s.contains("samsung"))return "SAMSUNG";
        return "ANDROID";
    }
    public static String instructions(String family) {
        switch(family) {
            case "HUAWEI":case "HONOR":return "在“应用启动管理”中找到 vijay ghost，关闭自动管理，允许自启动、关联启动和后台活动。可在最近任务中锁定此应用。";
            case "XIAOMI":return "在应用设置中允许“后台自启动”，将省电策略设为“无限制”。不同 MIUI / HyperOS 版本可在设置中搜索这些名称。";
            case "OPPO":return "在应用的“耗电管理 / 电池使用”中允许后台活动，并在启动管理中允许自启动。ColorOS、OxygenOS 和 realme UI 的入口名称可能不同。";
            case "VIVO":return "在 i 管家 / 应用管理中允许自启动，在“后台耗电管理”中允许应用继续运行。OriginOS 不同版本可在设置内搜索这些项目。";
            case "SAMSUNG":return "在“电池 → 后台使用限制”中，将 vijay ghost 加入“从不休眠的应用”；在应用电池设置中选择不受限制。";
            default:return "进入应用详情 → 电池 / 应用电池用量，允许后台使用并选择不受限制。请保持通知开启。";
        }
    }
}
