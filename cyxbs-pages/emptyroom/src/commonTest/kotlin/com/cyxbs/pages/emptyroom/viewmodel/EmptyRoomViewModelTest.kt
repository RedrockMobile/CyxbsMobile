package com.cyxbs.pages.emptyroom.viewmodel

import com.cyxbs.components.config.serializable.defaultJson
import com.cyxbs.components.utils.network.ApiException
import com.cyxbs.components.utils.network.ApiWrapper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class EmptyRoomViewModelTest {

  @Test
  fun singleSectionMapsToZeroBasedIndexWithoutDoubleDecrement() {
    val firstSection = QueryParam(week = 10, day = 2, build = 2, sections = setOf(1))
    val secondSection = QueryParam(week = 10, day = 2, build = 2, sections = setOf(2))

    assertEquals("0", firstSection.toEmptyRoomBean().section)
    assertEquals("1", secondSection.toEmptyRoomBean().section)
  }

  @Test
  fun multipleSectionsAreSortedAndCommaSeparated() {
    val param = QueryParam(week = 10, day = 2, build = 2, sections = setOf(3, 1, 2))
    val bean = param.toEmptyRoomBean()

    assertEquals("10", bean.week)
    assertEquals("2", bean.weekday)
    assertEquals("2", bean.buildNum)
    assertEquals("0,1,2", bean.section)
  }

  @Test
  fun extractEmptyRoomsAcceptsStandardSuccessAndCacheHitStatus233() {
    val status200 = defaultJson.decodeFromString<ApiWrapper<List<String>>>(
      """{"data":["2100","2311"],"info":"success","status":200}""",
    )
    val status233 = defaultJson.decodeFromString<ApiWrapper<List<String>>>(
      """{"data":["2100","2311"],"info":"success","status":233}""",
    )
    val status233NullData = defaultJson.decodeFromString<ApiWrapper<List<String>>>(
      """{"data":null,"info":"success","status":233}""",
    )

    assertEquals(listOf("2100", "2311"), status200.extractEmptyRooms())
    assertEquals(listOf("2100", "2311"), status233.extractEmptyRooms())
    assertEquals(emptyList(), status233NullData.extractEmptyRooms())
  }

  @Test
  fun extractEmptyRoomsThrowsApiExceptionOnFailureStatus() {
    val failure = defaultJson.decodeFromString<ApiWrapper<List<String>>>(
      """{"data":null,"info":"failure","status":20000}""",
    )

    val exception = assertFailsWith<ApiException> {
      failure.extractEmptyRooms()
    }
    assertEquals(20000, exception.status)
  }
}
