package io.github.andrewhnn.agent.model;

oneway interface IModelCallback {
    /** JSON array: [{"text":"..","lang":"vi","startMs":0,"endMs":1200}] */
    void onSegments(int id, String json);
    void onText(int id, String text);
    void onError(int id, String message);
}
