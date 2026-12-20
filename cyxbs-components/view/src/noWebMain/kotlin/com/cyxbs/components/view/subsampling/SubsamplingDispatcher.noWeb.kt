package com.cyxbs.components.view.subsampling

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

internal actual val subsamplingDecodeDispatcher: CoroutineDispatcher = Dispatchers.IO
