#pragma once
#include "config_store.h"
#include <stdatomic.h>
bool ble_link_run(const device_config_t *cfg, const atomic_bool *cancel);
