// 场景装配只使用已注册的配置和真实 Screen，不反射控件或修改输入树。
Probe.openConfiguration = function() {
    return JSON.parse(String(this.type('com.meteorite.tools.probe.client.ConfigClientProbe').open(this.client())));
};
Probe.configurationValues = function() {
    return JSON.parse(String(this.type('com.meteorite.tools.probe.client.ConfigClientProbe').values()));
};
'ui scenarios installed';
