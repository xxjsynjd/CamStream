# 独立构建：不依赖 OBS 源码树，直接用已安装的 libobs 头文件与库
cmake_minimum_required(VERSION 3.16)
project(remote-camera LANGUAGES C)

set(CMAKE_C_STANDARD 11)

find_path(OBS_INCLUDE_DIR obs.h PATH_SUFFIXES obs)
find_library(OBS_LIB NAMES obs libobs)
find_package(JPEG REQUIRED)

# 插件侧 TLS（rc_tls.inc）用 mbedTLS 3.x 做 HTTPS 客户端 + 证书指纹 pinning
find_path(MBEDTLS_INCLUDE_DIR mbedtls/ssl.h)
find_library(MBEDTLS_LIB NAMES mbedtls)
find_library(MBEDX509_LIB NAMES mbedx509)
find_library(MBEDCRYPTO_LIB NAMES mbedcrypto)

if(NOT OBS_INCLUDE_DIR OR NOT OBS_LIB)
  message(FATAL_ERROR "找不到 libobs，请先安装 OBS 开发包（libobs-dev / obs-studio）")
endif()

add_library(remote-camera MODULE ../remote-camera.c)
if(NOT MBEDTLS_INCLUDE_DIR OR NOT MBEDTLS_LIB)
  message(FATAL_ERROR "找不到 mbedTLS，请先安装开发包（libmbedtls-dev / mbedtls）")
endif()

target_include_directories(remote-camera PRIVATE ${OBS_INCLUDE_DIR} ${MBEDTLS_INCLUDE_DIR})
target_link_libraries(remote-camera PRIVATE ${OBS_LIB} JPEG::JPEG
  ${MBEDTLS_LIB} ${MBEDX509_LIB} ${MBEDCRYPTO_LIB})

set_target_properties(remote-camera PROPERTIES
  PREFIX ""
  OUTPUT_NAME "remote-camera"
)

if(APPLE)
  set_target_properties(remote-camera PROPERTIES SUFFIX ".so")
endif()

message(STATUS "libobs: ${OBS_LIB}")
message(STATUS "headers: ${OBS_INCLUDE_DIR}")
