(function() {
    const recipeCardProbe = Probe.type('com.meteorite.tools.probe.client.recipecards.RecipeCardProbe');

    Probe.recipeCardBegin = function(token, filters) {
        // @java static RecipeCardProbe#begin(String,String) -> String
        return JSON.parse(String(recipeCardProbe.begin(token, JSON.stringify(filters))));
    };
    Probe.recipeCardStep = function(token) {
        // @java static RecipeCardProbe#step(String) -> String
        return JSON.parse(String(recipeCardProbe.step(token)));
    };
    Probe.recipeCardPage = function(token, offset) {
        // @java static RecipeCardProbe#page(String,int) -> String
        return JSON.parse(String(recipeCardProbe.page(token, offset)));
    };
    Probe.recipeCardSubmit = function(token, index, options) {
        // @java static RecipeCardProbe#submit(String,int,String) -> String
        return String(recipeCardProbe.submit(token, index, JSON.stringify(options)));
    };
    Probe.recipeCardStatus = function(id) {
        // @java static RecipeCardProbe#status(String) -> String
        return JSON.parse(String(recipeCardProbe.status(id)));
    };
    return 'recipe-cards-installed';
}());
