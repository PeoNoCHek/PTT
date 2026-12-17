// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package com.paddle.ocr

data class PaddleOCRConfig(
    val detImgMode: String = "BGR",
    val detLimitSideLen: Int = 64,
    val detLimitType: String = "min",
    val detMaxSideLimit: Int = 4000,
    val detThresh: Float = 0.3f,
    val detBoxThresh: Float = 0.6f,
    val detUnclipRatio: Float = 1.5f,
    val detMaxCandidates: Int = 3000,
    val detUseDilation: Boolean = false,
    val detScoreMode: String = "fast",
    val detBoxType: String = "quad",
    val recScoreThresh: Float = 0.0f,
    val recBatchSize: Int = 1,
    /**
     * [Detector.PADDLE] — DBNet из `models/det/inference.onnx`;
     * [Detector.SURYA] — EfficientViT из `models/det/surya_det.onnx`;
     * [Detector.HYBRID] — выбор по каждой странице отдельно.
     *
     * <p><b>Замеры.</b> На 45 страницах учебника Surya даёт CER по странице
     * 10.74 % против 26.15 % у Paddle. На сканах задачника с формулами картина
     * обратная: Surya находит в 2–4 раза меньше регионов (стр. 500: 29 против 108),
     * потому что ищет блоки текста, а не отдельные символы формул.
     */
    val detector: Detector = Detector.PADDLE,
    /**
     * [ReadingOrder.BOX_SORTER] — прежний порядок по первой точке контура;
     * [ReadingOrder.CENTRE] — по центру прямоугольника.
     */
    val readingOrder: ReadingOrder = ReadingOrder.BOX_SORTER,
) {
    enum class Detector {
        PADDLE,
        SURYA,
        HYBRID,
        ;

        /** Нужно ли загружать модель Surya для этого режима. */
        public fun loadsSurya(): Boolean = this != PADDLE
    }

    enum class ReadingOrder {
        BOX_SORTER,
        CENTRE,
    }
}
