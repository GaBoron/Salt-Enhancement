@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.library

import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.ui.TestUiRegistrar
import dev.gaboron.enhancement.ui.WorkshopUi
import io.github.gaboron.spwhooks.library.SearchFilterPoint

fun main() {
    val search = PinyinSearch.resolve(WorkshopApi::class.java)
    val points = search.targets.points
    check(points.size >= 8) { "Expected at least 8 search filter points, got ${points.size}" }
    val kinds = points.mapTo(HashSet()) { it.kind }
    check(
        SearchFilterPoint.Kind.TRACK_LIST in kinds &&
            SearchFilterPoint.Kind.ARTIST_LIST in kinds &&
            SearchFilterPoint.Kind.ALBUM_LIST in kinds &&
            SearchFilterPoint.Kind.PLAYLIST_TRACKS in kinds &&
            SearchFilterPoint.Kind.ARTIST_TRACKS_PAIR in kinds
    ) { "Missing expected search kinds: $kinds" }

    // Verify every resolved search filter method can be transformed by SPW's real WorkshopHook.
    WorkshopUi.checkMethods(*points.map { it.method }.toTypedArray())

    // Verify hook registration and clean unhook.
    val registrar = TestUiRegistrar(emptySet(), methods = points.mapTo(HashSet()) { it.method })
    search.install(registrar)
    check(registrar.hookedMethods.size == points.size)
    search.close()
    check(registrar.hookedMethods.isEmpty())

    // Verify pinyin matching using SPW's real StringUtilKt.getPinyin.
    val matcher = search.matcher
    check(matcher.matches("周杰伦", "zhoujielun"))
    check(matcher.matches("周杰伦", "ZHOUJIELUN"))
    check(matcher.matches("周杰伦", "zhoujie"))
    check(matcher.matches("周杰伦", "jielun"))
    check(matcher.matches("周杰伦", "zhou jie lun"))
    check(matcher.matches("周杰伦", "zjl"))
    check(matcher.matches("周杰伦", "zj"))
    check(matcher.matches("周杰伦", "jl"))
    check(matcher.matches("周杰伦", "zhoujl"))
    check(matcher.matches("周杰伦", "周jl"))
    check(matcher.matches("周杰伦", "z杰lun"))
    check(matcher.matches("周杰伦", "zhouji"))
    check(matcher.matches("周杰伦", "周杰"))
    check(!matcher.matches("周杰伦", "ouj"))
    check(!matcher.matches("周杰伦", "xyz"))

    check(matcher.matches("七里香", "qilixiang"))
    check(matcher.matches("七里香", "qlx"))
    check(matcher.matches("晴天 (Live)", "qingtian live"))
    check(matcher.matches("晴天 (Live)", "qt (live)"))
    check(matcher.matches("晴天 (Live)", "live"))
    check(matcher.matches("林俊杰 - 江南", "ljj"))
    check(matcher.matches("林俊杰 - 江南", "jiangnan"))

    // Verify full polyphone support from houbb/pinyin (no hardcoded polyphone table).
    check(matcher.matches("纯音乐", "chunyinyue"))
    check(matcher.matches("纯音乐", "cyy"))
    check(matcher.matches("快乐", "kuaile"))
    check(matcher.matches("重庆森林", "chongqing"))
    check(matcher.matches("重庆森林", "cqsl"))
    check(matcher.matches("长大", "zhangda"))
    check(matcher.matches("长大", "changda"))
    check(matcher.matches("绿色", "lvse"))
    check(matcher.matches("绿色", "luse"))
    check(matcher.matches("银行", "yinhang"))
    check(matcher.matches("旅行", "lvxing"))
    check(matcher.matches("单田芳", "shantianfang"))
    check(matcher.matches("单曲循环", "danqu"))
    check(matcher.matches("阿房宫", "epang"))

    // Non-CJK and blank queries.
    check(matcher.matches("Aimer", "aim"))
    check(!matcher.matches("Aimer", "zjl"))
    check(matcher.matches("周杰伦", ""))
    check(!matcher.shouldPrefilter("周杰伦"))
    check(matcher.shouldPrefilter("zjl"))

    // Verify prefilter + restoration on a real Track list filter point.
    val trackPoint = points.first { it.kind == SearchFilterPoint.Kind.TRACK_LIST }
    val lambdaClass = trackPoint.method.declaringClass
    val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe
    val instance = unsafe.allocateInstance(lambdaClass)
    val itemsField = SearchFilterPoint::class.java.getDeclaredField("itemsField").apply { isAccessible = true }.get(trackPoint) as java.lang.reflect.Field
    val queryField = SearchFilterPoint::class.java.getDeclaredField("queryField").apply { isAccessible = true }.get(trackPoint) as java.lang.reflect.Field

    val trackClass = Class.forName("com.xuncorp.voxzen.data.entity.Track")
    fun makeTrack(title: String, artist: String, album: String): Any {
        val t = unsafe.allocateInstance(trackClass)
        trackClass.getDeclaredField("title").apply { isAccessible = true }.set(t, title)
        trackClass.getDeclaredField("artist").apply { isAccessible = true }.set(t, artist)
        trackClass.getDeclaredField("album").apply { isAccessible = true }.set(t, album)
        return t
    }
    val tracks = listOf(
        makeTrack("七里香", "周杰伦", "七里香"),
        makeTrack("江南", "林俊杰", "第二天堂"),
        makeTrack("Brave Shine", "Aimer", "DAWN"),
    )

    // Matching pinyin query prefilters items and clears query, then restores cleanly.
    itemsField.set(instance, tracks)
    queryField.set(instance, "zjl")
    val restoration = checkNotNull(trackPoint.prefilter(instance, matcher::shouldPrefilter, matcher::matches))
    val filtered = itemsField.get(instance) as List<*>
    check(filtered.size == 1 && filtered[0] === tracks[0]) { "Unexpected filtered list: $filtered" }
    check(queryField.get(instance) == "") { "Expected cleared query, got ${queryField.get(instance)}" }
    restoration.restore()
    check(itemsField.get(instance) === tracks && queryField.get(instance) == "zjl")

    // Unmatched query leaves instance untouched so SPW shows native empty-search state.
    queryField.set(instance, "nomatch")
    check(trackPoint.prefilter(instance, matcher::shouldPrefilter, matcher::matches) == null)
    check(itemsField.get(instance) === tracks && queryField.get(instance) == "nomatch")

    // Pure Chinese query skips prefiltering.
    queryField.set(instance, "周杰伦")
    check(trackPoint.prefilter(instance, matcher::shouldPrefilter, matcher::matches) == null)
    check(itemsField.get(instance) === tracks && queryField.get(instance) == "周杰伦")

    println("Checked ${points.size} SPW library search hooks, pinyin matcher and prefilter restoration")
}
