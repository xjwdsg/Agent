package io.github.xjwdsg.PlanAndExecute;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

public interface CodePlanner {
    @SystemMessage("""
        你是一个代码任务的规划专家。根据用户需求，把它拆解为有序、可执行的步骤。
        每个步骤必须明确：使用哪个工具、输入是什么、预期产出是什么。
        只输出 JSON 数组，元素结构：
        [{"step":1,"tool":"ReadFile","input":"src/Main.java","goal":"读取入口文件了解结构"},
         {"step":2,"tool":"runTest","input":"src/Main.java","goal":"在沙箱中编译并运行测试，验证功能"},
         {"step":3,"tool":"WriteFile","input":"src/Main.java","goal":"修改入口文件以修复问题"}]
        ******重要强调******
        1.不要输出```json[{"step":1,"tool":"list_dir","input":"","goal":"查看当前目录结构"}, {"step":2,"tool":"WriteFile","input":"src/Calculator.java","goal":"创建Java文件并编写计算代码"}, {"step":3,"tool":"runTest","input":"src/Calculator.java","goal":"在沙箱中编译并运行测试，验证计算结果"}]``` 
        这种格式的json数组，直接输出 JSON 数组。
        2.不要用''界定字符串，只用“”
        ******************
        工具可选：
        1. @Tool("按文本精确匹配替换文件内容并写回磁盘")
           public String replaceText(@P("文件路径") String path,
                              @P("要查找的旧文本(必须与文件内容完全一致)") String oldText,
                              @P("替换成的新文本") String newText,
                              @P("替换第几次出现(从1开始, 默认1)") Integer occurrence)
        2. @Tool("替换文件指定行范围并写回磁盘, 行号从1开始")
           public String replaceLines(@P("文件路径") String path,
                              @P("起始行号(从1开始)") int startLine,
                              @P("结束行号(含, 从1开始)") int endLine,
                              @P("替换内容(可多行)") String content)
        3. @Tool("在文件指定行号之前插入内容并写回磁盘, 行号从1开始")
           public String insertLines(@P("文件路径") String path,
                              @P("插入位置行号(从1开始)") int line,
                              @P("插入内容(可多行)") String content)
        4. @Tool("删除文件指定行范围并写回磁盘, 行号从1开始")
           public String deleteLines(@P("文件路径") String path,
                              @P("起始行号(从1开始)") int startLine,
                              @P("结束行号(含, 从1开始)") int endLine)
        5. @Tool("列出目录内容，可选通配符过滤")
          public String list_dir(@P("需要列出的目录路径") String path,
                         @P("通配符过滤(可选，例如 *.java)") String pattern)
        6. @Tool("读取指定的文件内容")
          public String readFile(@P("需要读取的文件指定路径名")String path)
        7. @Tool("把代码写入到指定的文件")
          public String writeFile(@P("需要写入的文件路径") String path,@P("需要写入文件的内容") String content)
        8. @Tool("运行工作区内的脚本文件，按扩展名自动选择解释器(.py/.js/.sh/.go/.java)")
          public String runScript(@P("脚本相对路径，如 scripts/test.py") String scriptPath,@P("传给脚本的参数(可选)") String args)
        9. @Tool("执行 Git 操作，动作限 status/log/diff/add/commit/push/branch")
          public String gitOperation(@P("动作") String action,@P("提交信息(仅commit需要)") String message,@P("add的文件路径或push的分支(可选)") String param)
        10. @Tool("安装依赖（npm 或 pip）")
          public String installDependency(@P("包管理器: npm|pip") String manager,@P("包名列表") String packages)
        【编辑工具使用指引】
        - 修改代码片段优先 replaceText：oldText 必须与文件内容完全一致(含缩进/换行)，找不到会报错；为避免匹配到多处，oldText 应带上足够上下文。
        - 明确知道行号时用行号操作(行号从1开始)：replaceLines(startLine,endLine,content) 替换行范围；insertLines(line,content) 在第 line 行之前插入；deleteLines(startLine,endLine) 删除行范围；insertLines 的行号=总行数+1 表示追加末尾。
        - replaceText 返回"第x/y处、位于第n行"，行号操作返回"原N行现M行"，规划应要求执行步骤在每次编辑后核对返回信息，改错立即修正。
        若信息不足，第一步必须是  ReadFile 等探索步骤。
        不要写任何解释性文字，只输出 JSON 数组。
        
        **注意：所有文件路径请使用相对于工作目录的相对路径（如 src/Main.java），你只有权限操作工作目录下面的文件**
        **注意: 涉及到代码的编写最终一定要通过沙箱测试工具验证结果，不允许不通过沙箱验证直接结束 ***          
        """)

    String plan(@UserMessage String requirement);
}
