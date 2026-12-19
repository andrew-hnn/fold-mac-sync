package io.github.andrewhnn.models

/** Entry point marker for the models library; real API lives in the speech package. */
object Models {
    val ortClass: String get() = ai.onnxruntime.OrtEnvironment::class.java.name
}
