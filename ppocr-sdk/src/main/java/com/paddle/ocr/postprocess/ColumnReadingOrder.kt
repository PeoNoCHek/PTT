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

package com.paddle.ocr.postprocess

import android.graphics.PointF
import com.paddle.ocr.model.OCRBox

/** Порядок чтения строк, устойчивый к выноскам и врезкам. */
object ColumnReadingOrder {

    /** Сверху вниз по центру, при равном центре — слева направо. */
    fun sort(boxes: List<OCRBox>): List<OCRBox> {
        if (boxes.size < 2) {
            return ArrayList(boxes)
        }
        return boxes.sortedWith(comparator)
    }

    /** Компаратор: порядок по центру, сначала вертикаль, затем горизонталь. */
    private val comparator = Comparator<OCRBox> { first, second ->
        val centreA = centreOf(first)
        val centreB = centreOf(second)
        val vertical = centreA.y.compareTo(centreB.y)
        if (vertical != 0) {
            vertical
        } else {
            centreA.x.compareTo(centreB.x)
        }
    }

    fun centreOf(box: OCRBox): PointF {
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (point in box.points) {
            left = minOf(left, point.x)
            top = minOf(top, point.y)
            right = maxOf(right, point.x)
            bottom = maxOf(bottom, point.y)
        }
        if (left > right) {
            // Прямоугольник без точек: центр в нуле, чтобы сортировка
            // не падала на повреждённых данных.
            return PointF(0f, 0f)
        }
        return PointF((left + right) * 0.5f, (top + bottom) * 0.5f)
    }
}
