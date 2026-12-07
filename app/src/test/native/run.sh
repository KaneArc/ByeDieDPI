#!/bin/sh
# Builds cpp/ws_window.c with the project's flags (against a minimal jni.h stub) and runs the behavioral test.
# Needs root: the hook only acts on port 443. Exit code 77 means 443 could not be bound.
set -e
cd "$(dirname "$0")"
gcc -std=c99 -O2 -Wall -Wno-unused -Wextra -Wno-unused-parameter -pedantic -Werror -I. \
    -c ../../main/cpp/ws_window.c -o /tmp/ws_window.o
gcc -std=gnu99 -Wall -I. ws_window_test.c /tmp/ws_window.o -Wl,--wrap=connect -lpthread -o /tmp/ws_window_test
/tmp/ws_window_test
