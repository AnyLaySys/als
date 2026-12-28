cmake_minimum_required(VERSION 3.22.1)
project(alg C)

add_library(alg SHARED log.c console.c)
add_library(termux SHARED termux.c)

foreach(target IN ITEMS alg termux)
    target_link_options(${target} PRIVATE -Wl,-z,max-page-size=16384)
    if(CMAKE_BUILD_TYPE MATCHES "^(Release|RelWithDebInfo|MinSizeRel)$")
        target_compile_options(${target} PRIVATE
            -Oz -ffunction-sections -fdata-sections -fvisibility=hidden -flto=thin)
        target_link_options(${target} PRIVATE
            -flto=thin -Wl,--gc-sections -Wl,--icf=safe)
    endif()
endforeach()

find_library(android_log_library log)

target_link_libraries(alg ${android_log_library})
