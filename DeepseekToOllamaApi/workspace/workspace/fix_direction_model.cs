using System;

public class Direction
{
    public long Id { get; set; }
    public DirectionType Type { get; set; }
    public VmpData VmpData { get; set; }
    public SmpData SmpData { get; set; }

    public Direction()
    {
        VmpData = new VmpData();
        SmpData = new SmpData();
    }
}

public enum DirectionType
{
    SMP,
    VMP
}

public class VmpData
{
    public string TicketNumber { get; set; }
    public DateTime IssueDate { get; set; }
    public string Kind { get; set; }
    public string Method { get; set; }
}

public class SmpData
{
    public string ServiceType { get; set; }
    public string Profile { get; set; }
}