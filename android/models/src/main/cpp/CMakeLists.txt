cmake_minimum_required(VERSION 3.22)
project(qnnwhisper CXX)
# The QNN headers are Qualcomm SDK files and are not redistributed in this repository: point QNN_INCLUDE at
# <QAIRT>/include/QNN (Gradle property qnnInclude). Without it this library is not built and Recap uses ONNX Runtime.
if(NOT QNN_INCLUDE)
  message(FATAL_ERROR "QNN_INCLUDE not set")
endif()
add_library(qnnwhisper SHARED qnn_runner.cpp)
target_include_directories(qnnwhisper PRIVATE ${QNN_INCLUDE} ${QNN_INCLUDE}/System)
target_compile_options(qnnwhisper PRIVATE -O2 -fno-exceptions -fno-rtti -Wall)
target_link_libraries(qnnwhisper log dl)
target_link_options(qnnwhisper PRIVATE -Wl,-z,max-page-size=16384)
