// Loads AI Hub QNN context binaries straight through the QNN C API. The binary is mmap'd read-only (file-backed,
// reclaimable pages) instead of being read into an anonymous buffer the way ONNX Runtime's QNN provider does.
#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstring>
#include <string>
#include <vector>
#include "QnnInterface.h"
#include "QnnContext.h"
#include "QnnGraph.h"
#include "System/QnnSystemInterface.h"
#include "System/QnnSystemContext.h"

#define TAG "QnnRunner"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {
QNN_INTERFACE_VER_TYPE g_qnn;
QNN_SYSTEM_INTERFACE_VER_TYPE g_sys;
Qnn_BackendHandle_t g_backend = nullptr;
Qnn_DeviceHandle_t g_device = nullptr;
bool g_ready = false;

struct Spec {
  std::string name;
  Qnn_Tensor_t tensor;  // copy of the graph's tensor descriptor
  uint32_t bytes;
};

struct Graph {
  Qnn_ContextHandle_t context = nullptr;
  Qnn_GraphHandle_t graph = nullptr;
  void* map = nullptr;
  size_t mapSize = 0;
  std::vector<Spec> in, out;
};

std::string tensorName(const Qnn_Tensor_t& t) {
  return t.version == QNN_TENSOR_VERSION_2 ? t.v2.name : t.v1.name;
}
Qnn_DataType_t tensorType(const Qnn_Tensor_t& t) { return t.version == QNN_TENSOR_VERSION_2 ? t.v2.dataType : t.v1.dataType; }
uint32_t tensorRank(const Qnn_Tensor_t& t) { return t.version == QNN_TENSOR_VERSION_2 ? t.v2.rank : t.v1.rank; }
uint32_t* tensorDims(const Qnn_Tensor_t& t) { return t.version == QNN_TENSOR_VERSION_2 ? t.v2.dimensions : t.v1.dimensions; }

uint32_t elementBytes(Qnn_DataType_t t) {
  switch (t) {
    case QNN_DATATYPE_FLOAT_16: case QNN_DATATYPE_INT_16: case QNN_DATATYPE_UINT_16: case QNN_DATATYPE_SFIXED_POINT_16:
    case QNN_DATATYPE_UFIXED_POINT_16: return 2;
    case QNN_DATATYPE_FLOAT_32: case QNN_DATATYPE_INT_32: case QNN_DATATYPE_UINT_32: return 4;
    case QNN_DATATYPE_INT_8: case QNN_DATATYPE_UINT_8: case QNN_DATATYPE_BOOL_8: case QNN_DATATYPE_SFIXED_POINT_8:
    case QNN_DATATYPE_UFIXED_POINT_8: return 1;
    default: return 0;
  }
}

// Dimension arrays handed out by the system context die with it, so copy them while it is still alive.
Spec makeSpec(const Qnn_Tensor_t& t) {
  Spec s;
  s.name = tensorName(t);
  s.tensor = t;
  auto* d = new std::vector<uint32_t>(tensorDims(t), tensorDims(t) + tensorRank(t));  // intentionally kept for the process lifetime
  if (s.tensor.version == QNN_TENSOR_VERSION_2) { s.tensor.v2.dimensions = d->data(); s.tensor.v2.name = nullptr; s.tensor.v2.isDynamicDimensions = nullptr; }
  else { s.tensor.v1.dimensions = d->data(); s.tensor.v1.name = nullptr; }
  uint64_t n = elementBytes(tensorType(t));
  for (uint32_t i = 0; i < tensorRank(t); i++) n *= tensorDims(t)[i];
  s.bytes = (uint32_t)n;
  return s;
}

void setClientBuf(Qnn_Tensor_t& t, void* data, uint32_t size) {
  if (t.version == QNN_TENSOR_VERSION_2) {
    t.v2.memType = QNN_TENSORMEMTYPE_RAW;
    t.v2.clientBuf.data = data;
    t.v2.clientBuf.dataSize = size;
  } else {
    t.v1.memType = QNN_TENSORMEMTYPE_RAW;
    t.v1.clientBuf.data = data;
    t.v1.clientBuf.dataSize = size;
  }
}

const char* tensorTypeName(const Qnn_Tensor_t& t) {
  switch (t.version == QNN_TENSOR_VERSION_2 ? t.v2.type : t.v1.type) {
    case QNN_TENSOR_TYPE_APP_WRITE: return "APP_WRITE";
    case QNN_TENSOR_TYPE_APP_READ: return "APP_READ";
    case QNN_TENSOR_TYPE_APP_READWRITE: return "APP_READWRITE";
    case QNN_TENSOR_TYPE_NATIVE: return "NATIVE";
    case QNN_TENSOR_TYPE_STATIC: return "STATIC";
    default: return "OTHER";
  }
}

void dump(const char* label, const std::vector<Spec>& v) {
  for (size_t i = 0; i < v.size(); i++) {
    const Qnn_Tensor_t& t = v[i].tensor;
    std::string dims;
    for (uint32_t d = 0; d < tensorRank(t); d++) dims += (d ? "x" : "") + std::to_string(tensorDims(t)[d]);
    uint64_t id = t.version == QNN_TENSOR_VERSION_2 ? t.v2.id : t.v1.id;
    uint32_t enc = t.version == QNN_TENSOR_VERSION_2 ? (uint32_t)t.v2.quantizeParams.quantizationEncoding : (uint32_t)t.v1.quantizeParams.quantizationEncoding;
    const Qnn_QuantizeParams_t& q = t.version == QNN_TENSOR_VERSION_2 ? t.v2.quantizeParams : t.v1.quantizeParams;
    float scale = enc == QNN_QUANTIZATION_ENCODING_SCALE_OFFSET ? q.scaleOffsetEncoding.scale : 0.f;
    int offset = enc == QNN_QUANTIZATION_ENCODING_SCALE_OFFSET ? q.scaleOffsetEncoding.offset : 0;
    LOGI("%s[%zu] %s v%d id=%llu %s dtype=0x%x dims=%s bytes=%u quantEnc=%u scale=%g offset=%d", label, i, v[i].name.c_str(), (int)t.version,
         (unsigned long long)id, tensorTypeName(t), (unsigned)tensorType(t), dims.c_str(), v[i].bytes, enc, scale, offset);
  }
}

void* openLib(const std::string& dir, const char* name) {
  std::string path = dir + "/" + name;
  void* h = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
  if (!h) h = dlopen(name, RTLD_NOW | RTLD_LOCAL);
  if (!h) LOGE("dlopen %s failed: %s", name, dlerror());
  return h;
}

std::string failure;
void throwJava(JNIEnv* env, const std::string& msg) {
  LOGE("%s", msg.c_str());
  jclass c = env->FindClass("java/lang/IllegalStateException");
  env->ThrowNew(c, msg.c_str());
}

bool init(const std::string& libDir) {
  if (g_ready) return true;
  void* htp = openLib(libDir, "libQnnHtp.so");
  void* sys = openLib(libDir, "libQnnSystem.so");
  if (!htp || !sys) { failure = "could not load libQnnHtp.so / libQnnSystem.so"; return false; }
  auto getProviders = (decltype(&QnnInterface_getProviders))dlsym(htp, "QnnInterface_getProviders");
  auto getSysProviders = (decltype(&QnnSystemInterface_getProviders))dlsym(sys, "QnnSystemInterface_getProviders");
  if (!getProviders || !getSysProviders) { failure = "missing QnnInterface_getProviders"; return false; }
  const QnnInterface_t** providers = nullptr; uint32_t n = 0;
  if (getProviders(&providers, &n) != QNN_SUCCESS || n == 0) { failure = "QnnInterface_getProviders failed"; return false; }
  bool found = false;
  for (uint32_t i = 0; i < n; i++) {
    auto v = providers[i]->apiVersion.coreApiVersion;
    if (v.major == QNN_API_VERSION_MAJOR && v.minor >= QNN_API_VERSION_MINOR) { g_qnn = providers[i]->QNN_INTERFACE_VER_NAME; found = true; break; }
  }
  if (!found) { failure = "no compatible QNN interface provider"; return false; }
  const QnnSystemInterface_t** sp = nullptr; uint32_t sn = 0;
  if (getSysProviders(&sp, &sn) != QNN_SUCCESS || sn == 0) { failure = "QnnSystemInterface_getProviders failed"; return false; }
  found = false;
  for (uint32_t i = 0; i < sn; i++) {
    auto v = sp[i]->systemApiVersion;
    if (v.major == QNN_SYSTEM_API_VERSION_MAJOR && v.minor >= QNN_SYSTEM_API_VERSION_MINOR) { g_sys = sp[i]->QNN_SYSTEM_INTERFACE_VER_NAME; found = true; break; }
  }
  if (!found) { failure = "no compatible QNN system interface provider"; return false; }
  Qnn_ErrorHandle_t e = g_qnn.backendCreate(nullptr, nullptr, &g_backend);
  if (e != QNN_SUCCESS) { failure = "backendCreate failed: " + std::to_string((long)e); return false; }
  if (g_qnn.deviceCreate) {
    e = g_qnn.deviceCreate(nullptr, nullptr, &g_device);
    if (e != QNN_SUCCESS) { LOGI("deviceCreate failed (%ld), continuing without", (long)e); g_device = nullptr; }
  }
  g_ready = true;
  return true;
}

}  // namespace

extern "C" {

// Returns a handle (pointer) to the loaded graph. `keepMapped` keeps the file mapped until free and asks the
// backend to reference it instead of copying (QNN_CONTEXT_CONFIG_PERSISTENT_BINARY).
JNIEXPORT jlong JNICALL Java_io_github_andrewhnn_models_speech_QnnNative_load(JNIEnv* env, jclass, jstring jlib, jstring jpath, jboolean keepMapped) {
  const char* l = env->GetStringUTFChars(jlib, nullptr);
  const char* p = env->GetStringUTFChars(jpath, nullptr);
  std::string libDir = l, path = p;
  env->ReleaseStringUTFChars(jlib, l);
  env->ReleaseStringUTFChars(jpath, p);
  if (!init(libDir)) { throwJava(env, failure); return 0; }
  int fd = open(path.c_str(), O_RDONLY);
  if (fd < 0) { throwJava(env, "cannot open " + path); return 0; }
  struct stat st; fstat(fd, &st);
  size_t size = (size_t)st.st_size;
  void* map = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
  close(fd);
  if (map == MAP_FAILED) { throwJava(env, "mmap failed for " + path); return 0; }
  auto* g = new Graph();
  g->map = map; g->mapSize = size;

  QnnSystemContext_Handle_t sctx = nullptr;
  if (g_sys.systemContextCreate(&sctx) != QNN_SUCCESS) { munmap(map, size); delete g; throwJava(env, "systemContextCreate failed"); return 0; }
  const QnnSystemContext_BinaryInfo_t* info = nullptr; Qnn_ContextBinarySize_t infoSize = 0;
  if (g_sys.systemContextGetBinaryInfo(sctx, map, size, &info, &infoSize) != QNN_SUCCESS || !info) {
    g_sys.systemContextFree(sctx); munmap(map, size); delete g; throwJava(env, "systemContextGetBinaryInfo failed"); return 0;
  }
  const QnnSystemContext_GraphInfo_t* graphs = nullptr; uint32_t numGraphs = 0;
  switch (info->version) {
    case QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_1: graphs = info->contextBinaryInfoV1.graphs; numGraphs = info->contextBinaryInfoV1.numGraphs; break;
    case QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_2: graphs = info->contextBinaryInfoV2.graphs; numGraphs = info->contextBinaryInfoV2.numGraphs; break;
    case QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_3: graphs = info->contextBinaryInfoV3.graphs; numGraphs = info->contextBinaryInfoV3.numGraphs; break;
    default: break;
  }
  if (numGraphs == 0) { g_sys.systemContextFree(sctx); munmap(map, size); delete g; throwJava(env, "no graphs in context binary"); return 0; }
  std::string graphName;
  auto take = [&](const char* name, uint32_t ni, Qnn_Tensor_t* ins, uint32_t no, Qnn_Tensor_t* outs) {
    graphName = name;
    for (uint32_t i = 0; i < ni; i++) g->in.push_back(makeSpec(ins[i]));
    for (uint32_t i = 0; i < no; i++) g->out.push_back(makeSpec(outs[i]));
  };
  switch (graphs[0].version) {
    case QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_1: { auto& v = graphs[0].graphInfoV1; take(v.graphName, v.numGraphInputs, v.graphInputs, v.numGraphOutputs, v.graphOutputs); break; }
    case QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_2: { auto& v = graphs[0].graphInfoV2; take(v.graphName, v.numGraphInputs, v.graphInputs, v.numGraphOutputs, v.graphOutputs); break; }
    case QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_3: { auto& v = graphs[0].graphInfoV3; take(v.graphName, v.numGraphInputs, v.graphInputs, v.numGraphOutputs, v.graphOutputs); break; }
    default: g_sys.systemContextFree(sctx); munmap(map, size); delete g; throwJava(env, "unknown graph info version"); return 0;
  }
  // Copy names (the system context owns the originals).
  g_sys.systemContextFree(sctx);
  // Names live in Spec::name; point the tensor copies at them.
  for (auto* list : {&g->in, &g->out}) for (auto& x : *list) {
    if (x.tensor.version == QNN_TENSOR_VERSION_2) x.tensor.v2.name = x.name.c_str(); else x.tensor.v1.name = x.name.c_str();
  }
  const QnnContext_Config_t persistent = {QNN_CONTEXT_CONFIG_PERSISTENT_BINARY, {nullptr}};
  QnnContext_Config_t cfg = QNN_CONTEXT_CONFIG_INIT;
  cfg.option = QNN_CONTEXT_CONFIG_PERSISTENT_BINARY;
  cfg.isPersistentBinary = 1;
  const QnnContext_Config_t* cfgs[] = {&cfg, nullptr};
  (void)persistent;
  Qnn_ErrorHandle_t e = g_qnn.contextCreateFromBinary(g_backend, g_device, keepMapped ? cfgs : nullptr, map, size, &g->context, nullptr);
  if (e != QNN_SUCCESS) { munmap(map, size); delete g; throwJava(env, "contextCreateFromBinary failed: " + std::to_string((long)e)); return 0; }
  e = g_qnn.graphRetrieve(g->context, graphName.c_str(), &g->graph);
  if (e != QNN_SUCCESS) { g_qnn.contextFree(g->context, nullptr); munmap(map, size); delete g; throwJava(env, "graphRetrieve failed: " + std::to_string((long)e)); return 0; }
  if (!keepMapped) {
    madvise(map, size, MADV_DONTNEED);
    munmap(map, size);
    g->map = nullptr;
  }
  dump("in", g->in);
  dump("out", g->out);
  LOGI("loaded %s: %zu inputs, %zu outputs, %zu MB binary (%s)", path.c_str(), g->in.size(), g->out.size(), size >> 20, keepMapped ? "kept mapped" : "unmapped");
  return (jlong)g;
}

// Per-tensor {scale, offset} from the context (real = (q + offset) * scale; offset is minus the zero point). {1, 0} if unquantized.
static jdoubleArray quant(JNIEnv* env, const std::vector<Spec>& v) {
  std::vector<jdouble> t;
  for (auto& s : v) {
    const Qnn_QuantizeParams_t& q = s.tensor.version == QNN_TENSOR_VERSION_2 ? s.tensor.v2.quantizeParams : s.tensor.v1.quantizeParams;
    if (q.quantizationEncoding == QNN_QUANTIZATION_ENCODING_SCALE_OFFSET) {
      t.push_back(q.scaleOffsetEncoding.scale);
      t.push_back(q.scaleOffsetEncoding.offset);
    } else { t.push_back(1.0); t.push_back(0.0); }
  }
  jdoubleArray a = env->NewDoubleArray((jsize)t.size());
  env->SetDoubleArrayRegion(a, 0, (jsize)t.size(), t.data());
  return a;
}
JNIEXPORT jdoubleArray JNICALL Java_io_github_andrewhnn_models_speech_QnnNative_inputQuant(JNIEnv* env, jclass, jlong h) { return quant(env, ((Graph*)h)->in); }
JNIEXPORT jdoubleArray JNICALL Java_io_github_andrewhnn_models_speech_QnnNative_outputQuant(JNIEnv* env, jclass, jlong h) { return quant(env, ((Graph*)h)->out); }

static jobjectArray names(JNIEnv* env, const std::vector<Spec>& v) {
  jclass sc = env->FindClass("java/lang/String");
  jobjectArray arr = env->NewObjectArray((jsize)v.size(), sc, nullptr);
  for (size_t i = 0; i < v.size(); i++) env->SetObjectArrayElement(arr, (jsize)i, env->NewStringUTF(v[i].name.c_str()));
  return arr;
}
JNIEXPORT jobjectArray JNICALL Java_io_github_andrewhnn_models_speech_QnnNative_inputNames(JNIEnv* env, jclass, jlong h) { return names(env, ((Graph*)h)->in); }
JNIEXPORT jobjectArray JNICALL Java_io_github_andrewhnn_models_speech_QnnNative_outputNames(JNIEnv* env, jclass, jlong h) { return names(env, ((Graph*)h)->out); }
JNIEXPORT jintArray JNICALL Java_io_github_andrewhnn_models_speech_QnnNative_inputBytes(JNIEnv* env, jclass, jlong h) {
  auto& v = ((Graph*)h)->in; jintArray a = env->NewIntArray((jsize)v.size());
  std::vector<jint> t; for (auto& s : v) t.push_back((jint)s.bytes);
  env->SetIntArrayRegion(a, 0, (jsize)t.size(), t.data()); return a;
}
JNIEXPORT jintArray JNICALL Java_io_github_andrewhnn_models_speech_QnnNative_outputBytes(JNIEnv* env, jclass, jlong h) {
  auto& v = ((Graph*)h)->out; jintArray a = env->NewIntArray((jsize)v.size());
  std::vector<jint> t; for (auto& s : v) t.push_back((jint)s.bytes);
  env->SetIntArrayRegion(a, 0, (jsize)t.size(), t.data()); return a;
}

// Buffers are direct ByteBuffers in the graph's input/output order.
JNIEXPORT void JNICALL Java_io_github_andrewhnn_models_speech_QnnNative_execute(JNIEnv* env, jclass, jlong h, jobjectArray ins, jobjectArray outs) {
  auto* g = (Graph*)h;
  std::vector<Qnn_Tensor_t> in, out;
  for (size_t i = 0; i < g->in.size(); i++) {
    jobject b = env->GetObjectArrayElement(ins, (jsize)i);
    Qnn_Tensor_t t = g->in[i].tensor;
    setClientBuf(t, env->GetDirectBufferAddress(b), g->in[i].bytes);
    in.push_back(t);
  }
  for (size_t i = 0; i < g->out.size(); i++) {
    jobject b = env->GetObjectArrayElement(outs, (jsize)i);
    Qnn_Tensor_t t = g->out[i].tensor;
    setClientBuf(t, env->GetDirectBufferAddress(b), g->out[i].bytes);
    out.push_back(t);
  }
  Qnn_ErrorHandle_t e = g_qnn.graphExecute(g->graph, in.data(), (uint32_t)in.size(), out.data(), (uint32_t)out.size(), nullptr, nullptr);
  if (e != QNN_SUCCESS) {
    dump("exec-in", g->in);
    dump("exec-out", g->out);
    throwJava(env, "graphExecute failed: " + std::to_string((long)e) + " (" + std::to_string(g->in.size()) + " inputs, " +
              std::to_string(g->out.size()) + " outputs, first input " + (g->in.empty() ? "-" : g->in[0].name) + ")");
  }
}

JNIEXPORT void JNICALL Java_io_github_andrewhnn_models_speech_QnnNative_free(JNIEnv*, jclass, jlong h) {
  auto* g = (Graph*)h;
  if (!g) return;
  if (g->context) g_qnn.contextFree(g->context, nullptr);
  if (g->map) munmap(g->map, g->mapSize);
  delete g;
}

}  // extern "C"
