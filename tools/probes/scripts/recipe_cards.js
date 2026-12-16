(function() {
    const recipeCardProbe = Probe.type('com.meteorite.tools.probe.client.recipecards.RecipeCardProbe');

    Probe.recipeCardBegin = function(token, filters) {
        return JSON.parse(String(recipeCardProbe.begin(token, JSON.stringify(filters))));
    };
    Probe.recipeCardStep = function(token) {
        return JSON.parse(String(recipeCardProbe.step(token)));
    };
    Probe.recipeCardPage = function(token, offset) {
        return JSON.parse(String(recipeCardProbe.page(token, offset)));
    };
    Probe.recipeCardSubmit = function(token, index, options) {
        return String(recipeCardProbe.submit(token, index, JSON.stringify(options)));
    };
    Probe.recipeCardStatus = function(id) {
        return JSON.parse(String(recipeCardProbe.status(id)));
    };
    return 'recipe-cards-installed';
}());
