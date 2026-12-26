#pragma once
#include "config_store.h"
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
bool ble_link_run(const device_config_t *cfg, const atomic_bool *cancel,
                  bool bonded_only, uint32_t search_timeout_ms);
