idf_component_register(SRCS "recorder.c" INCLUDE_DIRS "." REQUIRES
    esp_driver_i2s capsule_bsp config_store notes_store note_logic nvs_flash)
