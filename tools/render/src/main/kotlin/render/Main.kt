package render

/** 引数に場面の名前を並べると、その場面だけを撮る。無ければ全部。 */
fun main(args: Array<String>) {
    val wanted = args.toSet()
    // 場面は分野ごとのファイルに分けてある（同時に別々の人が足しても衝突しないように）。
    val all = Scenes.all() + DsScenes.all() + ComponentScenes.all() + ShellScenes.all() + SoundScenes.all() +
        DuelScenes.all() + EditorScenes.all() + LibraryScenes.all() + TrainScenes.all()
    if (args.contentEquals(arrayOf("list"))) {
        all.keys.forEach(::println)
        return
    }
    val unknown = wanted - all.keys
    if (unknown.isNotEmpty()) println("unknown scenes: $unknown (known: ${all.keys})")
    all.filter { wanted.isEmpty() || it.key in wanted }.forEach { (name, run) ->
        println("== $name")
        run()
    }
    println("out: ${outDir.absolutePath}")
}
