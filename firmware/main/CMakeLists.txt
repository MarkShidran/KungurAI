idf_component_register(SRCS "main.c" REQUIRES capsule_bsp recorder config_store notes_store sync_engine usb_msc ble_link note_logic nvs_flash esp_timer fatfs)
