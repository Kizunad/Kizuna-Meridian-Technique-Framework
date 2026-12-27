package dev.kizuna.meridian.technique.longbody;

import java.util.List;

/** 一条长身子怎么分节，从头往尾排。 */
public record BodyPlan(List<Section> sections) {
    /** 一节：多长、多粗（半径），打中算哪个部位；部位名填伤害附属里按身体模板登记的瞄准组名。 */
    public record Section(double length, double radius, String part) {
        public Section {
            if (!(length > 0) || !(radius > 0) || part.isBlank()) {
                throw new IllegalArgumentException("每节都要有长度、半径和部位名");
            }
        }
    }

    public BodyPlan {
        sections = List.copyOf(sections);
        if (sections.isEmpty()) {
            throw new IllegalArgumentException("至少要有一节");
        }
    }

    public double length() {
        return sections.stream().mapToDouble(Section::length).sum();
    }
}
