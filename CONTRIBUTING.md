# 贡献指南

感谢你帮助改进课醒。

## 提交问题

请提供：

- Android 版本和设备型号
- 应用版本和构建类型
- 可复现步骤
- 预期结果和实际结果
- 相关日志或截图

请勿上传真实课堂录音、完整转写、API Key、证书或其他个人信息。

## 提交代码

提交前运行：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

涉及录音、通知、模型下载或数据库的改动，请补充对应的单元测试或说明无法自动测试的部分。

## 改提醒规则

改 `app/src/main/java/com/classcue/kexing/engine/` 里判断点名、提问或名字的代码，都要过 `AlertBaselineTest`。它用当前规则重判约 7.5 万句话和 1.1 万组连续对话（各按三种间隔），与 `app/src/test/resources/alert-baseline/` 里记录的结果逐句比较：提不提醒、算哪一类、震动强弱，有一处不同就不通过。其他测试只检查想到了的说法：0.3.3 发布前它们全部通过，“下面要点名了”却已经不再提醒。

它不检查：句子没说完时的提前提醒、语音识别本身的对错、真实教室录音。

不通过时，失败信息分“不再提醒”“不再检查”“震动变弱”“新增提醒”“类型或强弱变了”“还没有记录”几类列出句子，完整清单在 `app/build/reports/alert-baseline/`。“叫叫叫叫叫强”这类结果怎么读，写在每个基线文件的开头。手写的句子就存在基线文件里，删掉一行等于取消这项检查，测试不会提醒，只能在提交的 diff 里看到。

1. 先看“不再提醒”。漏掉一次点名，学生可能被记缺勤；多震一次只是打扰。每一类都要说得出为什么该安静。
2. 不是有意的，改规则，不要改基线。
3. 都是有意的，再更新基线，和规则放在同一个提交里，并在说明里写清楚哪些句子变了、为什么：

   ```bash
   ./gradlew testDebugUnitTest --tests "*AlertBaselineTest*" -PupdateAlertBaseline
   ```

发现漏报或误报的真实说法时：

1. 把句子加到 `phrases.tsv` 末尾；带名字的加到 `named-phrases.tsv`，名字写成 `～`。只写句子，并先去掉真实姓名和学号。
2. 运行测试，先不带更新参数。没有结果的句子会让测试不通过，并显示现在的规则怎么判断：

   ```bash
   ./gradlew testDebugUnitTest --tests "*AlertBaselineTest*"
   ```

3. 判断不对就先改规则，对了再更新基线。更新只是把当时的结果记下来，不管对不对。

### 按整句判断的小模型

规则没认出的宣布点名，再由 `RollCallModel` 按整句的用词判断，例如“趁还没下课我把人再过一遍”。它只增加提醒，不改变规则已有的结果。每个字词的分数在 `roll-call-model.tsv`，由 `tools/roll-call-model/train.py` 算出，不要手改。

发现它漏报或误报时：

1. 把说法加到 `app/src/test/resources/cue-corpus/training.tsv`，宣布点名标 `rollcall`，其他标 `lecture`。一两句教不会它，同一类说法最好一次加十几句。
2. 重新训练，约一分钟，需要 Python 和 numpy：

   ```bash
   python tools/roll-call-model/train.py
   ```

   报告里每组句子的成绩，都来自没见过这些作者的模型。“整节课误报”最要紧：一节课约一千句，误报千分之一就是每节课多响一次。
3. 运行 `BlindCorpusTest` 和 `AlertBaselineTest`，看清楚变化，再更新基线。

`blind-f.tsv` 和 `blind-lessons.tsv` 只用来验收。不要拿它们训练，也不要照着里面的句子改规则，否则就不知道新说法认不认得出了。

### 发布前

看看这一版相对上一版改变了哪些提醒：

```bash
git diff 上一版的标签 -- app/src/test/resources/alert-baseline
```

最初的基线记录的是 0.3.3 的结果，0.3.3 的标签里还没有这些文件，所以下一次发布时用加入基线的那个提交来比较。升级 `icu4j` 会换掉拼音和分词数据，也可能让结果变化。
