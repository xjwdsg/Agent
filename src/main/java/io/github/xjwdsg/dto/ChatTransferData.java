package io.github.xjwdsg.dto;

import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Builder
@Data
@EqualsAndHashCode
public class ChatTransferData {
    private Integer SessionId;
    private Integer UserId;

}
