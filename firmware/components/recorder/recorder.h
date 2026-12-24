#pragma once
#include <stdbool.h>
typedef enum { REC_MORE, REC_SAVED, REC_SHORT, REC_FAILED } rec_result_t;
bool recorder_start(unsigned minutes);
rec_result_t recorder_step(bool stop);
