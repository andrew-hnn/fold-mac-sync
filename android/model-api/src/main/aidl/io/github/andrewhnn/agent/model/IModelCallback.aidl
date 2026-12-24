package io.github.andrewhnn.agent.model;

oneway interface IModelCallback {
    void onText(int id, String text);
    void onError(int id, String message);
}
