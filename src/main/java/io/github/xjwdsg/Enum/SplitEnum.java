package io.github.xjwdsg.Enum;

public enum SplitEnum {
    SPLIT_BY_SENTENCE("按句切分",1),
    SPLIT_BY_PARAGRAPH("按段切分",2),
    SPLIT_BY_RECURSIVE("递归切分",3),
    SPLIT_BY_BIGMODEL("大模型切分",4);
    private String splitName;
    private Integer splitId;
    private SplitEnum(String splitName, Integer splitId){
        this.splitName = splitName;
        this.splitId = splitId;
    }
    public String getSplitName() {
        return splitName;
    }
    public Integer getSplitId() {
        return splitId;
    }
}
