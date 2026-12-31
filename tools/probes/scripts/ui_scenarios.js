// 场景装配只使用已注册的配置和真实 Screen，不反射控件或修改输入树。
Probe.openConfiguration = function() {
    this.type('com.meteorite.tools.probe.client.ConfigClientProbe').open(this.client());
    return this.screenName();
};
'ui scenarios installed';
